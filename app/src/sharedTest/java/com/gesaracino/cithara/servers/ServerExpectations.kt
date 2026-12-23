package com.gesaracino.cithara.servers

import androidx.test.platform.app.InstrumentationRegistry

/*
 * What each server of the API compatibility environment (tools/api-compat) is expected to do and to
 * hold, for the integration suites (JVM, package `servertest`) and the end-to-end suites (device).
 *
 * This file is in `sharedTest`: it compiles in the JVM unit-test source set and in the instrumented
 * one, so it imports nothing from Robolectric, nothing JVM-only, and reads no file.
 *
 * Where the numbers come from, so a change is a change of the source, not a guess:
 * - operations and sign-in: docs/api/SERVER_COMPATIBILITY_MATRIX.md (rows with status UNSUPPORTED and
 *   C-02), which is read from each server's source code, not from a run. A running server may differ:
 *   that is what the integration suites find, and a suite that finds a difference records it with
 *   `@OpenFinding` or corrects this file with the evidence;
 * - extensions: docs/api/OPENSUBSONIC_EXTENSIONS.md, table "The extension list as each server
 *   declares it" (an extension that a server declares only with a plugin is left out);
 * - accounts: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md section 11;
 * - dataset: tools/api-compat/dataset/expected.yaml (`counts` and `count_adjustments`).
 *
 * Nothing here is a secret, an address of a real server or a credential.
 */

/** The test accounts of a server (design section 11). The secrets file has `<ROLE>_USER` and so on. */
enum class AccountRole { ADMIN, USER, SPECIAL, LIMITED }

/** How the default (token) sign-in behaves on a server: matrix row C-02. */
enum class TokenSignIn {
    /** The account password gives a valid token. */
    WORKS,

    /** Only with the server's special secret as password (LMS API key, Ampache Subsonic password). */
    WITH_SPECIAL_SECRET,

    /** The server refuses it (Nextcloud Music: error 41). Legacy sign-in is needed. */
    REFUSED,
}

/** What the dataset of `tools/api-compat/dataset` nominally holds (`expected.yaml`, `counts`). */
data class DatasetCounts(
    val songs: Int,
    val albums: Int,
    val artists: Int,
    val playlists: Int,
    val genres: Int,
)

/**
 * The expectations for one server.
 *
 * @property name the name the gate uses (`-PserverIt=<name>`) and the folder of `tools/api-compat/servers`
 * @property unsupportedOperations operations the server does not implement (wire names, no `.view`)
 * @property extensions OpenSubsonic extensions the server declares (empty with [openSubsonic] false)
 * @property accounts the accounts `init.sh` creates
 * @property albumDelta documented change to the nominal album count (`count_adjustments`)
 * @property songDelta documented change to the nominal song count
 * @property unsettledAlbumCases ids of the dataset's cases whose effect on the album count is not
 * documented yet; the recording run settles them (the count may then differ from the documented one)
 * @property unsettledSongCases the same for the song count
 * @property radioWriters the account roles that may create, update and delete radio stations, with the evidence in the comment of each server below. A role that is not listed
 * is refused by the server. Empty for a server without radio. A real run that contradicts this is a failing case; the
 * set is corrected only with evidence, never to make a case pass.
 * @property podcastWriters the account roles that may add and remove podcast channels and episodes. A role that is not
 * listed is refused by the server (Subsonic error 50). Every role unless the server is known to restrict it; a restriction
 * is recorded only with evidence.
 * @property downloadsPodcastEpisodeFiles false when the `download` operation refuses the stream id of a podcast episode
 * (the id the app downloads it by), although `stream` accepts it. LMS 3.82.0 answers it with Subsonic error 10 ("required
 * parameter 'id' is missing") and HTTP 400: its handler takes only ids of its own music entities. The specification
 * describes the `id` of `download` as a file obtained from `getMusicDirectory`, and the `streamId` of an episode as the id "used
 * for streaming", so neither says that `download` takes it.
 */
class ServerExpectation internal constructor(
    val name: String,
    val displayName: String,
    val version: String,
    val port: Int,
    val openSubsonic: Boolean,
    val tokenSignIn: TokenSignIn,
    val extensions: Set<String>,
    val unsupportedOperations: Set<String>,
    val accounts: Set<AccountRole>,
    val albumDelta: Int,
    val songDelta: Int,
    val unsettledAlbumCases: Set<String>,
    val unsettledSongCases: Set<String>,
    val radioWriters: Set<AccountRole> = emptySet(),
    val podcastWriters: Set<AccountRole> = AccountRole.entries.toSet(),
    val downloadsPodcastEpisodeFiles: Boolean = true,
) {
    /** False when the matrix says the server has no handler for [operation] (`getPodcasts.view` is `getPodcasts`). */
    fun supportsOperation(operation: String): Boolean = operation.removeSuffix(".view") !in unsupportedOperations

    /** True when the server declares the OpenSubsonic extension [extension] (the name is case sensitive). */
    fun declaresExtension(extension: String): Boolean = extension in extensions

    /** True when an account of [role] may create, update and delete radio stations on this server (see [radioWriters]). */
    fun mayWriteRadio(role: AccountRole): Boolean = role in radioWriters

    /** True when an account of [role] may add and remove podcast channels and episodes on this server (see [podcastWriters]). */
    fun mayWritePodcasts(role: AccountRole): Boolean = role in podcastWriters

    /** True when `init.sh` creates the account [role] on this server. */
    fun hasAccount(role: AccountRole): Boolean = role in accounts

    /** Albums the dataset gives on this server according to `expected.yaml`, unsettled cases not counted. */
    val documentedAlbums: Int get() = ServerExpectations.NOMINAL.albums + albumDelta

    /** Songs the dataset gives on this server according to `expected.yaml`, unsettled cases not counted. */
    val documentedSongs: Int get() = ServerExpectations.NOMINAL.songs + songDelta

    /** True when no case of the dataset has an unknown effect on the album count. */
    val albumCountSettled: Boolean get() = unsettledAlbumCases.isEmpty()

    /** True when no case of the dataset has an unknown effect on the song count. */
    val songCountSettled: Boolean get() = unsettledSongCases.isEmpty()

    override fun toString(): String = "ServerExpectation($name $version)"
}

/**
 * The five servers under test. Use [forServer] with the gate's name, or [selected] for the server
 * the current run was started for.
 */
object ServerExpectations {

    /** Nominal dataset counts (`expected.yaml`, `counts`): 17 albums, 663 tracks, 15 artists, 6 playlists, 12 genres. */
    val NOMINAL = DatasetCounts(songs = 663, albums = 17, artists = 15, playlists = 6, genres = 12)

    /** The system property the Gradle gate sets (`-PserverIt=<server>`), and the instrumentation argument of an end-to-end run. */
    const val SERVER_KEY = "cithara.serverIt.server"
    const val INSTRUMENTATION_ARGUMENT = "serverIt"

    // The three format cases whose presence in getAlbum of "Format Sampler" is not settled on any server.
    private val UNSETTLED_FORMATS = setOf("t-formats-04", "t-formats-06", "t-formats-07")

    val LMS = ServerExpectation(
        name = "lms",
        displayName = "LMS",
        version = "3.82.0",
        port = 4603,
        openSubsonic = true,
        tokenSignIn = TokenSignIn.WITH_SPECIAL_SECRET,
        extensions = setOf(
            "apiKeyAuthentication", "formPost", "getPodcastEpisode", "indexBasedQueue",
            "songLyrics", "sonicSimilarity", "topSongsByArtistId", "transcodeOffset", "transcoding",
        ),
        unsupportedOperations = setOf(
            "getInternetRadioStations", "createInternetRadioStation", "updateInternetRadioStation",
            "deleteInternetRadioStation",
            "getShares", "createShare", "updateShare", "deleteShare",
        ),
        accounts = setOf(AccountRole.ADMIN, AccountRole.USER, AccountRole.LIMITED),
        albumDelta = 0,
        songDelta = 0,
        unsettledAlbumCases = setOf("t-noalbum-01"),
        unsettledSongCases = UNSETTLED_FORMATS,
        // Radio: none. Every radio operation is "not supported" (matrix; INTEG-026 aServerWithoutRadioAnswersNotSupportedOnEveryRadioOperation).
        radioWriters = emptySet(),
        // Podcast writes: administrator only. SubsonicResource.cpp restricts createPodcastChannel and the other podcast writes
        // to UserType::ADMIN; a USER gets error 50 (device run of 2026-12-20, LMS log "code = 50").
        podcastWriters = setOf(AccountRole.ADMIN),
        // `download` of an episode's stream id: error 10 / HTTP 400 (raw request on 2026-12-20); `stream` of it works.
        downloadsPodcastEpisodeFiles = false,
    )

    val NAVIDROME = ServerExpectation(
        name = "navidrome",
        displayName = "Navidrome",
        version = "0.64.2",
        port = 4601,
        openSubsonic = true,
        tokenSignIn = TokenSignIn.WORKS,
        extensions = setOf(
            "formPost", "indexBasedQueue", "playbackReport", "songLyrics",
            "topSongsByArtistId", "transcodeOffset", "transcoding",
        ),
        unsupportedOperations = setOf(
            "getPodcasts", "getNewestPodcasts", "refreshPodcasts", "createPodcastChannel",
            "deletePodcastChannel", "deletePodcastEpisode", "downloadPodcastEpisode",
        ),
        accounts = setOf(AccountRole.ADMIN, AccountRole.USER, AccountRole.SPECIAL),
        albumDelta = 0,
        songDelta = 0,
        unsettledAlbumCases = setOf("al-comp-bare", "t-noalbum-01"),
        unsettledSongCases = UNSETTLED_FORMATS,
        // Radio writes: administrator only. An ordinary (USER) and the SPECIAL account get Subsonic error 50 on a create
        // (an end-to-end run of E2E016, and the real-server run of 2026-12-16 with a raw createInternetRadioStation per role).
        radioWriters = setOf(AccountRole.ADMIN),
    )

    val GONIC = ServerExpectation(
        name = "gonic",
        displayName = "Gonic",
        version = "0.23.0",
        port = 4602,
        openSubsonic = true,
        tokenSignIn = TokenSignIn.WORKS,
        extensions = setOf("formPost", "songLyrics", "topSongsByArtistId", "transcodeOffset", "transcoding"),
        unsupportedOperations = setOf("getShares", "createShare", "updateShare", "deleteShare"),
        accounts = setOf(AccountRole.ADMIN, AccountRole.USER, AccountRole.SPECIAL, AccountRole.LIMITED),
        albumDelta = 1, // al-orchard: discs in separate directories are separate albums
        songDelta = 0,
        unsettledAlbumCases = setOf("al-single", "t-noalbum-01"),
        unsettledSongCases = UNSETTLED_FORMATS,
        // Radio writes: administrator only. USER, SPECIAL and LIMITED get Subsonic error 50 on a create (real-server run of
        // 2026-12-16, a raw createInternetRadioStation per role, status failed, error 50).
        radioWriters = setOf(AccountRole.ADMIN),
        // Podcast writes: administrator only (device run of E2E016 as USER, 2026-12-20: the add is refused after one request).
        podcastWriters = setOf(AccountRole.ADMIN),
    )

    val AMPACHE = ServerExpectation(
        name = "ampache",
        displayName = "Ampache",
        version = "8.4.0",
        port = 4604,
        openSubsonic = true,
        tokenSignIn = TokenSignIn.WITH_SPECIAL_SECRET,
        extensions = setOf(
            "apiKeyAuthentication", "formPost", "getPodcastEpisode", "indexBasedQueue",
            "playbackReport", "songLyrics", "topSongsByArtistId", "transcodeOffset", "transcoding",
        ),
        // startScan is not lacking: Ampache answers it with ok and a scanStatus, and does nothing (PROTO-001, FU-60
        // item 3: ampache-8.4.0/startScan/unsupported-scan.json). No answer says "not supported" for it.
        unsupportedOperations = emptySet(),
        accounts = setOf(AccountRole.ADMIN, AccountRole.USER, AccountRole.SPECIAL, AccountRole.LIMITED),
        albumDelta = 0,
        songDelta = 0,
        unsettledAlbumCases = setOf("al-comp-noaa", "al-comp-bare", "t-noalbum-01"),
        unsettledSongCases = UNSETTLED_FORMATS,
        // Radio writes: administrator only (access level 75). USER, SPECIAL and LIMITED get Subsonic error 50 on a create
        // (real-server run of 2026-12-16, a raw createInternetRadioStation per role, status failed, error 50).
        radioWriters = setOf(AccountRole.ADMIN),
    )

    val NEXTCLOUD = ServerExpectation(
        name = "nextcloud",
        displayName = "Nextcloud Music",
        version = "3.3.1",
        port = 4605,
        openSubsonic = true,
        tokenSignIn = TokenSignIn.REFUSED,
        extensions = setOf("apiKeyAuthentication", "formPost", "getPodcastEpisode", "indexBasedQueue", "songLyrics"),
        unsupportedOperations = setOf(
            "getShares", "createShare", "updateShare", "deleteShare",
            "deletePodcastEpisode", "downloadPodcastEpisode", "startScan",
        ),
        accounts = setOf(AccountRole.ADMIN, AccountRole.USER),
        albumDelta = 0,
        songDelta = 0,
        unsettledAlbumCases = setOf("t-noalbum-01"),
        unsettledSongCases = UNSETTLED_FORMATS,
        // Radio writes: every user. Stations are per user in Nextcloud Music; both ADMIN and USER got ok on a create
        // (real-server run of 2026-12-16, a raw createInternetRadioStation per role).
        radioWriters = setOf(AccountRole.ADMIN, AccountRole.USER),
    )

    /** Every server, in the gate's order. */
    val all: List<ServerExpectation> = listOf(NAVIDROME, GONIC, LMS, AMPACHE, NEXTCLOUD)

    /** The names the gate accepts. */
    val names: List<String> get() = all.map { it.name }

    /** The expectations of the server called [name]; fails with the list of known names otherwise. */
    fun forServer(name: String): ServerExpectation =
        all.firstOrNull { it.name == name }
            ?: throw IllegalArgumentException("Unknown server '$name'; use one of ${names.joinToString()}")

    /**
     * The server this run is for, or null when the run is not for a server: the JVM gate's system
     * property [SERVER_KEY] (`-PserverIt=<server>`), else the instrumentation argument
     * [INSTRUMENTATION_ARGUMENT] (`-Pandroid.testInstrumentationRunnerArguments.serverIt=<server>`).
     * Same opt-in idea as the performance tests: no argument, no server, and the end-to-end suite
     * skips with a reason.
     */
    fun selected(): ServerExpectation? {
        val name = System.getProperty(SERVER_KEY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: instrumentationArgument()
            ?: return null
        return forServer(name)
    }

    private fun instrumentationArgument(): String? = try {
        InstrumentationRegistry.getArguments().getString(INSTRUMENTATION_ARGUMENT)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        // Plain JVM without an instrumentation: there is no argument.
        null
    }
}
