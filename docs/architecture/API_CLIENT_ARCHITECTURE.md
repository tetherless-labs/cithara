# How the API client works

Date: 2026-12-31. Code: `main` at 04c90cdd; support, answers, writes and the server profile as of the changes after 98cc6dcf; playlist parsing and the podcast and decade limits as of the changes after c51c6f25; playlist visibility rules and the sign-in repair as of the changes after d1b37c8f.

This document explains how Cithara talks to its music server. It describes the code as it is, not a plan: it holds no gap analysis and no target design. The one requirement it states, for a user's pull to refresh (section 6), is cross-referenced to the gaps of `OFFLINE_FIRST.md`. Every statement was checked against the source unless it is marked "library behaviour" (what Retrofit or OkHttp does by itself) or "inference".

Path shorthand: `M/` = `app/src/main/java/com/gesaracino/cithara/`, `S/` = `M/subsonic/`, `T/` = `app/src/test/`.

Related documents: [`OFFLINE_FIRST.md`](OFFLINE_FIRST.md) (what the app does with the answers: saved copies, outboxes, offline state), [`docs/api/upstream-issues/`](../api/upstream-issues/README.md) (defects of single servers) and the [architecture decision records](decisions/README.md).

## 1. The idea in one page

Cithara speaks the **Subsonic API, version 1.16.1, in JSON**, with the **OpenSubsonic** extensions where a server declares them. The servers it is tested against are Navidrome, Gonic, LMS, Ampache and Nextcloud Music.

The client is the package `S/`. It has four jobs:

1. **Send API calls.** One Retrofit interface per group of operations, over one OkHttp configuration (`RetrofitClient`).
2. **Sign in.** Token sign-in by default, password sign-in when the server refuses the token (`S/auth`).
3. **Say what an answer means.** One value, `ApiOutcome`, for every answer, whatever carried it (`S/protocol`).
4. **Know the server.** What it is, what it supports, what it gets wrong (`S/profile`).

Music, downloads and covers do **not** go through Retrofit. The client only builds their URLs (`S/media`); the player, the downloader and the image loader fetch them with their own HTTP stacks (section 10).

```mermaid
flowchart TB
    subgraph CALLERS["Callers"]
        REPO["Repositories<br/>M/repository"]
        SYNC["Library sync<br/>M/library/remote"]
        OUT["Outboxes<br/>likes and plays"]
        SIGN["Sign-in<br/>SystemRepository"]
        MEDIA["Player, downloads, covers"]
    end

    subgraph CLIENT["API client: M/subsonic"]
        SUB["Subsonic<br/>address + common parameters"]
        API["13 endpoint clients<br/>+ Retrofit services"]
        RC["RetrofitClient<br/>OkHttp, Gson, interceptors, HTTP cache"]
        AUTH["auth<br/>SignInNegotiator"]
        PROTO["protocol<br/>ApiOutcome, classifier,<br/>versions, write transport"]
        PROF["profile and capability<br/>ServerProfile, OperationCapabilities,<br/>ServerPolicies"]
        MURL["media<br/>MediaUrlFactory, MediaResponseGuard"]
    end

    SERVER[("Subsonic / OpenSubsonic server")]

    REPO --> API
    SYNC --> API
    OUT --> API
    SIGN --> AUTH --> API
    API --> SUB
    API --> RC --> SERVER
    MEDIA --> MURL --> SUB
    MEDIA -->|"own HTTP stacks"| SERVER
    REPO -.->|"reads"| PROTO
    REPO -.->|"asks"| PROF
    PROF -.->|"ping, getOpenSubsonicExtensions"| RC
```

## 2. The building blocks

| Package | Main classes | Job |
|---|---|---|
| `S/` | `Subsonic`, `SubsonicPreferences`, `RetrofitClient`, `SubsonicApiException` | One server connection: address, user, credentials, the common parameters, the HTTP stack |
| `S/api/<group>/` | `XxxClient` + `XxxService`, 13 groups | The operations. The service is the Retrofit interface; the client adds the common parameters |
| `S/base/` | `ApiResponse`, `Version` | The `subsonic-response` envelope; version comparison |
| `S/models/` | 78 classes (`SubsonicResponse`, `Child`, `AlbumID3`, …) | The JSON shapes, read by Gson |
| `S/auth/` | `SignInNegotiator`, `RetrofitSignInTransport`, `PasswordEncoding` | Sign-in and its fallback |
| `S/protocol/` | `ApiOutcome`, `ApiOutcomeClassifier`, `OperationVersions`, `WriteTransport` | What an answer means; which operation exists in which API version; GET or form POST for long writes |
| `S/profile/` | `ServerProfile`, `ServerProfileStore`, `ServerProfileRefresher`, `ServerPolicies` | What is known about each saved server |
| `S/capability/` | `AnswerEvidenceClassifier`, `OperationCapabilities`, `ServerOperations` | What a raw answer proves, and whether an operation is supported |
| `S/media/` | `MediaUrlFactory`, `MediaResponseGuard`, `MediaAnswerCheck`, `TranscodeFormats` | Media URLs, and refusing an error sent in place of media |
| `S/lyrics/` | `LyricsChoice` | Chooses the lyrics variant to show |
| `S/utils/` | `CacheUtil`, `EmptyDateTypeAdapter`, `JsonMembers`, `StringUtil` | HTTP cache rules, lenient dates, which members an answer held, MD5 |

Libraries (`gradle/libs.versions.toml`): Retrofit 2.11.0 with the Gson converter, OkHttp's logging interceptor 5.0.0-alpha.14, Media3 1.11.1. The build declares no OkHttp version of its own; the client uses an OkHttp 5 API (`cacheUrlOverride`), so OkHttp 5.0.0-alpha.14 arrives with the logging interceptor (inference from the version catalog).

### The pieces inside the client

```mermaid
classDiagram
    class Subsonic {
        +getUrl() String
        +getParams() Map
        +newTokenPair() TokenPair
        +getBrowsingClient()
        +getPlaylistClient()
        +getXxxClient() 13 in all
    }
    class SubsonicPreferences {
        serverUrl
        username
        clientName Cithara
        authentication
    }
    class BrowsingClient {
        +getArtist(id) Call~ApiResponse~
        +getAlbum(id) Call~ApiResponse~
    }
    class BrowsingService {
        <<Retrofit interface>>
        getArtist() GET
        getAlbum() GET
    }
    class RetrofitClient {
        retrofit
        CALL_TIMEOUT_MILLIS = 120000
    }
    class ApiResponse {
        subsonicResponse
    }
    Subsonic --> SubsonicPreferences : reads
    Subsonic --> BrowsingClient : creates on first use
    BrowsingClient --> BrowsingService : calls
    BrowsingClient --> RetrofitClient : builds its own
    BrowsingService --> ApiResponse : returns
```

Three facts follow from this shape:

- **A `Subsonic` is one connection.** It holds the address and the credentials of one server and creates each endpoint client the first time it is asked for.
- **Each endpoint client builds its own `RetrofitClient`**, so its own `OkHttpClient` (`BrowsingClient.java:20` and the twelve others). One `Subsonic` in full use therefore owns up to 13 OkHttp clients. All of them share one `Cache` object (section 6).
- **Every operation returns `Call<ApiResponse>`.** There is one envelope type for all answers; the caller picks the part it wants from `SubsonicResponse` (`artist`, `album`, `playlists`, …).

## 3. Who builds a client

There is no dependency injection. A `Subsonic` is built by hand, in five places:

| Client | Built by | Points at | Used by |
|---|---|---|---|
| **Session client** | `App.getSubsonicClientInstance(false)`, a static field, built from the preferences | The address of the signed-in server | Almost everything: 15 repositories, the media URL builders, the player service, the reachability probe |
| **Pinned to an address** | `App.getSubsonicClientInstance(String)` | One given address, with the session's credentials | Share creation (`SharingRepository`), with the signed-in server's address |
| **For a saved server** | `App.getSubsonicClientInstance(Server)` | A `server` row, with the row's user and password | The server list's status check, the sign-in screens, the profile refresher |
| **Sync client** | `LibraryRemoteDataSourceFactory.forServer(id)` | The `server` row of the id the job captured; cached per id, rebuilt when address, user, password or method change | Library sync |
| **Other sign-in method** | `SystemRepository.clientFor(method)` | The session's server, with the other sign-in method | The password fallback of sign-in |

The session client is replaced, never changed:

- `App.getSubsonicClientInstance(true)` rebuilds it after a sign-in or a change of sign-in method. Nothing else replaces it: the app has one address per server and never moves between addresses.

Callers do not keep the session client. They ask for it at each call, so the next call after a sign-in uses the new one.

The sync does not use the session client on purpose: sign-in writes the server id before it rebuilds the session client, so for a moment the session client can belong to another server than the id a job captured (`LibraryRemoteDataSourceFactory.kt`, class comment).

## 4. One API call, end to end

```mermaid
sequenceDiagram
    participant R as Repository
    participant C as BrowsingClient
    participant S as BrowsingService (Retrofit)
    participant O as OkHttp interceptors
    participant H as HTTP cache
    participant N as Server

    R->>C: App.getSubsonicClientInstance(false).getBrowsingClient().getArtist(id)
    C->>S: getArtist(subsonic.getParams(), id)
    S-->>R: a Call of ApiResponse
    R->>S: enqueue(callback)
    S->>O: GET /rest/getArtist with u, t, s, v=1.16.1, c=Cithara, f=json, id
    O->>H: request (cache key without credentials, new salt)
    alt answered by the network
        H->>N: request + the server's custom headers
        N-->>H: JSON
    else phone has no network, or a stored read while the server is unreachable
        H-->>O: stored answer, or a synthetic 504
    end
    O-->>S: response
    S-->>R: onResponse, on the main thread
```

### The request

- **Address.** `Subsonic.getUrl()` is the server address plus `/rest/`; a slash doubled by a trailing slash of the address is collapsed, never the `//` after the scheme (a host name may start with `rest`). Media URLs, download keys and cover keys are built from it, so its output must not change for an existing address. An address Retrofit cannot parse (blank, no scheme, a host with a space) is replaced by the placeholder `https://localhost/rest/`, so the client still builds and the call fails through the normal failure callback instead of crashing (`RetrofitClient.sanitizeBaseUrl`).
- **Operation.** The Retrofit path is the bare operation name (`getArtist`), without `.view`.
- **Common parameters.** `Subsonic.getParams()` gives `u`, the credentials (`t` and `s`, or `p`), `v=1.16.1`, `c=Cithara` and `f=json`. Every service method takes them as a `@QueryMap`, then its own `@Query` parameters.
- **Method.** GET for everything, reads and writes alike, except the three long writes of section 9.

### The interceptors

OkHttp runs application interceptors in the order they were added (`RetrofitClient.getOkHttpClient`):

```mermaid
flowchart LR
    P["1. ProbeTimeoutInterceptor<br/>a probe's own deadline"] --> A["2. ServerReachabilityInterceptor<br/>answered or not?"]
    A --> B["3. ServerLogInterceptor<br/>records what went wrong"]
    B --> C["4. HttpLoggingInterceptor<br/>debug builds, credentials redacted"]
    C --> D["5. offlineInterceptor<br/>no network, or a stored read<br/>while unreachable: cache only"]
    D --> E["6. apiCacheKeyInterceptor<br/>cache key without credentials,<br/>new salt per call"]
    E --> F[("OkHttp cache<br/>10 MB")]
    F --> G["7. ServerHeaders<br/>network interceptor:<br/>custom headers"]
    G --> H["8. failedRefreshInterceptor<br/>network interceptor: a failed<br/>refresh is not stored"]
    H --> N(("Server"))
```

| # | Interceptor | File | What it does |
|---|---|---|---|
| 1 | `ProbeTimeoutInterceptor` | `M/core/network/ProbeProfile.kt` | For a request tagged `ProbeDeadline` (every `ping` except the one before a play report, [§9](#9-writes)), applies that deadline as its connect and read timeout, so a probe's timeout is its own failure (recorded by 2) rather than a cancel |
| 2 | `ServerReachabilityInterceptor` | `M/core/network/` | For requests to the server's address, by evidence. An answer from the network records "reachable"; 502, 503 and 504 also set the server problem `GatewayError`, a 2xx clears a gateway error and nothing else (reads follow redirects, so a 2xx does not disprove the `AddressRedirects` problem of a write: that one ends when a write is confirmed, the server is edited, or the active server changes), and 401 sets the sign-in flag. A connect-phase failure (refused, unknown host, no route, connect timeout, a TLS handshake, peer-verification or certificate failure) records "unreachable" with its cause (`FailureCause`). Any other failure (read timeout, reset, cut-off answer, an `SSLException` in mid-exchange) records nothing: it starts one confirming probe (the tagged `ping`, at most one per 30 s, never while unreachable), and only the probe's own failure, a timeout included, records "unreachable". A failure while the device has no network, a cache-only answer and a user cancel change nothing. This is what feeds `OfflineMode` (`isOffline` and `status`) |
| 3 | `ServerLogInterceptor` | `M/diagnostics/` | When the server log is on, records an error status, a Subsonic `failed` answer or no answer. It peeks the body and never consumes it |
| 4 | `HttpLoggingInterceptor` | OkHttp | Headers in debug builds, nothing in release. `u`, `p`, `t`, `s`, `apiKey` and the `Location` header are redacted |
| 5 | `CacheUtil.offlineInterceptor` | `S/utils/` | When the phone has no network, or the active server is marked UNREACHABLE and the request is a plain GET of a `CacheUtil.STORED_READ_OPERATIONS` read (`getMusicFolders`, `getIndexes`, `getMusicDirectory`, `getShares`, `getPodcasts`, `getNewestPodcasts`, `getSimilarSongs(2)`) without `no-cache` (SCR-17): adds `only-if-cached, max-stale=30 days`. Never for a POST or a `no-store` request |
| 6 | `CacheUtil.apiCacheKeyInterceptor` | `S/utils/` | Section 5 (new salt) and section 6 (cache key) |
| 7 | `ServerHeaders.createInterceptor()` | `M/util/` | Network interceptor: adds the user's custom headers and those of registered sources (for example basic auth), only for the signed-in server's own origin, checked again on every redirect |
| 8 | `CacheUtil.failedRefreshInterceptor` | `S/utils/` | Network interceptor, for a GET of a `STORED_READ_OPERATIONS` read with `no-cache` and without `no-store` only. An answer that holds no usable list, a redirect included, gets `Cache-Control: no-store` on the response, so the copy stays; status and body are unchanged and a redirect is followed as before (section 6) |

The client certificate, when one is set, is applied to the same client (`ClientCertManager`).

### Time limits

| Limit | Value |
|---|---|
| Whole call | 120 s (`RetrofitClient.CALL_TIMEOUT_MILLIS`) |
| Connect | 10 s (`RetrofitClient.CONNECT_TIMEOUT_SECONDS`) |
| Read, write | 20 s each (`READ_TIMEOUT_SECONDS`, `WRITE_TIMEOUT_SECONDS`) |
| `ping` | The `ping` before a play report has its own limit of 30 s ([§9](#9-writes)). Every other one: by probe profile (`ProbeProfile`), as the connect and read timeout. `BACKGROUND` (the foreground ping, the confirming probe, the probe when the network returns, the `outbox-held-retry` wake-up, a `download-retry` run, the car's recheck while the server is unreachable): the smaller of twice the ping setting (in seconds) and 10 s. `USER` ("Try again", the check before a play request): 12 s. The whole call is bounded at twice the timeout plus 1 s (`SystemClient.ping`). The probes started through `ServerReachability.probeNow` ("Try again", the check before a play request, the confirming probe, the probe when the network returns, the `outbox-held-retry` wake-up, a `download-retry` run, the car's recheck) are single-flight: a background probe joins any probe in flight, a user probe joins a user probe. The foreground ping (`MainActivity`) is sent on its own |

### The answer

- **Parsing.** Gson, lenient, with three adapters: `EmptyDateTypeAdapter` (an empty or unreadable date is null; ISO-8601 with any number of fraction digits), `BookmarksDeserializer` and `JsonMembersAdapterFactory`. Gson reads `null` like a member left out, so the last one records on list containers, albums, artists and playlists which members were sent and which as `null`. Only code that replaces saved data reads it ([when an answer replaces saved data](OFFLINE_FIRST.md#when-an-answer-replaces-saved-data)).
- **Envelope.** `ApiResponse.subsonicResponse` starts as a `failed` response, so an answer without the wrapper reads as failed, not as a crash.
- **Thread.** `enqueue` callbacks arrive on the main thread (library behaviour: Retrofit on Android). The sync and the profile refresher use `awaitResponse()` from coroutines instead.
- **Meaning.** Retrofit only separates "a response arrived" from "no response". What the response means is decided by the caller, with the helpers of section 7.

## 5. Sign-in and credentials

### Two methods

| Method | Sent as | When |
|---|---|---|
| **Token** (default) | `t` = MD5(password + salt), `s` = salt | Always, unless the server is saved as "Legacy" |
| **Password** ("Legacy", `isLowSecurity`) | `p` = `enc:` + hex of the password's UTF-8 bytes (`PasswordEncoding`) | When the user chose it, or when the server refused the token |

In token mode there are two pairs:

- **The stored pair**, made at sign-in and kept in the preferences. It goes out in `ping` and in every media URL.
- **A new pair for each API call.** `apiCacheKeyInterceptor` replaces `t` and `s` of each GET with a new 16-character salt and its token (`SubsonicAuthentication.newPair`), as the specification asks. The pair comes from the client the interceptor is installed in, so two clients never mix. With no password in memory the stored pair goes out as before.

### The negotiation

`SignInNegotiator` sends at most two pings:

```mermaid
flowchart TD
    A["ping with the saved method"] --> B{"answer"}
    B -->|"accepted"| OK["Success"]
    B -->|"error 41 or 42<br/>on the token method"| C{"HTTPS address?"}
    B -->|"error 40: wrong user name or password"| F["Failure, never retried"]
    B -->|"no answer, anything else"| F
    C -->|"yes"| D["ping with the password method"]
    C -->|"no"| E["NeedsPasswordConsent:<br/>the password is not sent,<br/>the user is asked first"]
    D -->|"accepted"| OK2["Success, method changed:<br/>saved in preferences and server row"]
    D -->|"anything else"| F
```

- `SystemRepository` runs it for the session (`checkUserCredential`) and for a server that is not signed in (the status check, where nothing is saved).
- `RetrofitSignInTransport` turns each ping into a `SignInAnswer`. Two answers say "this address is not a Subsonic server" (`NotSubsonicAnswerException`): an HTTP 404 with no Subsonic envelope, and a body that is not JSON.
- A failed Subsonic answer becomes a `SubsonicApiException`, with the code, the server's message, the server `type` and the method that was tried.

### Open offline and the unverified session

Signing in needs a ping the server answers. When the server list's sign-in fails with `DeviceOffline` or `Unreachable` (not a refusal, a certificate or an error answer), the failure path resets the server preferences as before, and `OfflineEntryRule.allowed(status, hasSecret, hasSavedLibrary)` decides whether the message offers **Open offline**: the server has a stored password (`ServerSignIn.needsPassword` is false) and a saved library (`LibrarySyncStateDao.newestSuccessAt` is not null). `OfflineEntry` makes the lookup; `LoginFragment.showSignInFailure` shows the action in place of Retry.

`OfflineSession.enter` writes only preferences and sends nothing: it saves the server through the same `saveServerPreference` a sign-in uses, sets the `session_unverified` preference (no Settings key, so no backup holds it) and records the server as last used. The app then opens as after a sign-in, minus `onOutboxAuthenticated` and the playlist refresh.

- **Cleared** by the next authenticated answer: `ServerReachability.recordSignedIn()` (ping `ok`, a successful sync, an accepted sign-in), the signal that clears "Sign in needed", calls `Preferences.markSessionVerified`. A reachable answer alone does not verify it. Also cleared by any sign-in, a failed sign-in and the sign-out.
- **Checked when the network returns:** the connectivity monitor's one callback for a returned or changed default network calls `ServerReachability.recheckAfterNetworkChange()`, which probes once (`ping`, background profile, after the 1.5 s debounce, single-flight) when the server is UNREACHABLE or the session is unverified (`Preferences.isSessionUnverified`), and only while the device is connected. It is one per network return and nothing polls; a verified session sends nothing. The probe's answer goes through `PingSignInState`: `ok` verifies the session, an authentication error sets "Sign in needed". The app coming to the foreground already pings through `MainActivity.pingServer`.
- **A refusal** (error 40, 41, 42 or 44 on a ping or a library sync step, HTTP 401, an outbox write or a download that needs authentication) sets "Sign in needed" as for any session; the flag stays until an accepted answer. A plain library read answered with error 40 does not set it by itself; the probe that follows a network change does, for an unverified session (COR-33).
- **Foreground ping:** while the flag is set and the device has no network, `MainActivity.pingServer` sends nothing, so an offline ping cannot reset the view. With a network the ordinary ping runs: a failed ping is then evidence.
- **Writes:** the entry sends none. A write queued earlier goes out with the stored credentials once the app is online, possibly before the first read; a server that refuses them answers an authentication error, the change pauses in `auth` (likes end their pass), and "Sign in needed" is set. Nothing is applied under refused credentials, so no gate was added.

### Where credentials are, and where they are not

- **Stored:** user, password, token, salt and the method, in the app's default preferences; the same per saved server in the `server` table. The app does not encrypt them itself.
- **On the wire:** in the query string of every GET. In the body of a form POST (section 9), so those URLs carry none.
- **Not in the HTTP cache:** section 6.
- **Cleared after a failed sign-in** in one write (`Preferences.clearSignIn`), so an ended process leaves all of the sign-in or none. The sign-out still removes the values one by one.
- **Incomplete sign-in:** at each start, before any client is built, `IncompleteSignInRepair` clears a password or token that has no user name or no server address. The sign-in screen then shows. Saved servers, libraries, downloads, waiting changes and other settings are not touched.
- **Not in logs:** the logging interceptor redacts them; the classifier, the server log and the sync keep only codes and exception type names, never a URL or an exception message.

## 6. The HTTP cache

The API client has an OkHttp disk cache of 10 MB in the app's cache directory.

| Rule | Detail |
|---|---|
| **One `Cache` object** | `RetrofitClient`'s companion creates one for each cache directory (in the app, one) and keeps it for the life of the process. Every API client shares it, and none closes it. OkHttp requires that one object alone uses a directory, and allows any number of clients to share that object ([`Cache` in OkHttp](https://github.com/square/okhttp/blob/parent-5.0.0-alpha.14/okhttp/src/main/kotlin/okhttp3/Cache.kt)). So what one client stores, the others can read at once |
| **When it answers** | Only when the phone has no network at all (`CacheUtil.isConnected()`, the connectivity snapshot, is false), or, for a plain GET of `STORED_READ_OPERATIONS` without `no-cache` or `no-store`, while the active server is marked UNREACHABLE (SCR-17). The request then becomes "cache only, up to 30 days old". If nothing is stored, OkHttp answers a synthetic 504. Online, OkHttp also answers by itself from a copy the server called fresh (see Online freshness). An answer from the app's own cache never counts as the server answering |
| **Only for network-only reads** | With a working network and an unreachable server every other read fails; the saved copies of the offline-first architecture cover it. Reachability that is still UNKNOWN sends the read to the network |
| **Cache key** | The URL without `t`, `s`, `p` and `apiKey`. Answers stored under this key hold no credential and survive a new sign-in or a new salt |
| **Left alone** | `ping` and the media operations (`stream`, `download`, `getCoverArt`, `getAvatar`, `hls`, `getCaptions`) keep their whole URL and the stored pair |
| **POST** | Never stored, never served from the cache |
| **A failed refresh is not stored** | For the refreshes of `STORED_READ_OPERATIONS` (interceptor 8). Usable is: HTTP 200, a Subsonic `ok`, and the operation's container present and not `null`; for shares, podcasts and newest episodes the list in it is not sent as `null`, nor is a channel's episode list when episodes were asked for. An empty list is usable. The whole body is read, unpacked, to decide. Redirects are not stored, so after one the copy is replaced only by a usable answer, kept under the address first asked (observed in OkHttp; the operation is read from that address, so a redirect to another page is judged too). Not covered: a plain read, whose failed answer can still replace the copy; values of an unexpected type inside the list |
| **One-time clear** | After the update that removed credentials from the keys, the app empties the cache once, when it creates the `Cache` object and before any client has it; a marker file in the no-backup directory records it |
| **Online freshness** | `CacheUtil.onlineInterceptor` would mark answers fresh for 60 s, but it is not installed (`RetrofitClient.kt:148` is commented out). Online, freshness is whatever the server's own cache headers say |

Because a GET can be answered from the cache, the callers that must not trust an old answer check `raw().networkResponse`:

- the library sync (`RemoteError.NotNetworkFresh`);
- the profile refresher, which sends `Cache-Control: no-cache`, so its answers are stored and it refuses a stored one;
- ratings and plays (`RatingAnswer`: a cached `ok` is "not sent", not "stored");
- the classifier itself, for the synthetic 504 (`ApiOutcome.CacheOnly`);
- the podcast and share loads: a refresh accepts only a network answer, and a plain load takes no empty list from the cache as an answer;
- the loads of pulls and of Discovery (`LoadOutcome.missedServer`);
- `AnswerEvidenceClassifier` (radio), and the saved artist info, top songs and album notes (`LoadOutcome.savable`).

### Reads sent by a user's pull to refresh

**Requirement.** An explicit pull must attempt to retrieve updated content from the server, so its request must bypass HTTP cache freshness when necessary. A conditional request answered by a valid 304 is acceptable; a locally cached answer accepted without asking the server is not. A probe alone does not satisfy it: when the server is reachable, the content request follows. The 3-second spinner limit of a pull is a UI rule and does not change the HTTP timeouts. Automatic reads keep the rules above. How the screens do it: `OFFLINE_FIRST.md`, §6.3. Open for the copy kept in the cache: G-21.

`no-cache` and `no-store` differ. With a network, the cache answers neither. A `no-cache` request keeps the new answer for offline use; a `no-store` request keeps nothing. `no-cache` sends an unconditional request, so this HTTP client gets no 304 there; a 304 occurs on a plain read of a stale copy that has a validator. Without a device network a plain or `no-cache` GET is answered from the cache alone, and a read that needs the server fails.

| Reads | Request | With a network |
|---|---|---|
| Library passes, forced or not: genres, playlists, album catalogue, artist index, album lists, starred lists, album and artist pages | `no-cache` (`…ForSync`) | Asks the server. `LibraryRemoteDataSource` rejects a cache-only answer (`NotNetworkFresh`) |
| Playlist page | `no-cache` (`getPlaylistForRefresh`) | Asks the server |
| Artist info, album notes, top songs, when the answer can replace the saved copy (every trigger) | `no-cache` (`…ForRefresh`) | Asks the server. Other readers, the car among them, send a plain GET |
| Pulls of music folders, server album lists, song lists by genre, filter or decade, and Flashback's year requests | `no-cache` (`getAlbumList2ForSync`, `…ForRefresh`) | Asks the server. Opening and reconnect send a plain GET, as do later pages of a genre |
| Discovery's pick, every trigger (its title shuffle sends a plain GET) | `no-cache` (`getRandomSongsForRefresh`) | Asks the server |
| Podcast lists and Home shares: pull, Retry, read after a change | `no-cache` (`getPodcastsForRefresh`, `getNewestPodcastsForRefresh`, `getSharesForRefresh`) | Asks the server and keeps the answer. Opening and reconnect send a plain GET; so does opening Home shares with no confirmed edit to account for |
| Folder index and directories: pull | `no-cache` (`getIndexesForRefresh`, `getMusicDirectoryForRefresh`) | Asks the server and keeps the answer. Opening and reconnect send a plain GET |
| Checks for a queued change: shares, podcasts, playlists | `no-store` (`*Fresh`) | Neither answers nor keeps |
| Checks for a queued change: radio | `no-cache, no-store` (`getInternetRadioStationsFresh`) | Neither answers nor keeps |
| Play queue read, library scan and its status, the song read for playback (`getSongForPlayback`) | `no-cache, no-store` | Neither answers nor keeps |
| Share writes: `createShare`, `updateShare`, `deleteShare` | `no-store` | Neither answers nor keeps |
| Profile refresh: its own `ping` and `getOpenSubsonicExtensions` | `no-cache` | Asks the server and keeps the answer; the reader refuses a stored one |
| Bookmark read, `ping`, `downloadPodcastEpisode` | `no-cache, no-store` | Neither answers nor keeps |
| Radio tab | `no-cache` (`getInternetRadioStationsForDisplay`) | Asks the server |

## 7. What an answer means

A Subsonic server can say "no" in many ways: an HTTP status, an HTTP 200 with `status: failed` and an error code, a plain-text page, or nothing. `ApiOutcomeClassifier` turns any of them into one `ApiOutcome`.

| Outcome | Meaning |
|---|---|
| `Ok` | A Subsonic `ok`, or real media bytes |
| `NotFound` | Error 70: the item is not on the server |
| `NotAuthorized` | Error 50: this user may not do this |
| `WrongCredentials` | Error 40 |
| `MethodRefused(code)` | Error 41 or 42: the sign-in method is refused |
| `AuthConflict(code)` | Error 43 or 44 |
| `MissingParameter` | Error 10 |
| `VersionMismatch(code)` | Error 20 or 30 |
| `ServerError(code, message)` | Any other Subsonic error |
| `Http(status)` | An HTTP error that nothing else explains |
| `Network(cause)` | No answer: timeout, refused or cut connection, TLS |
| `CacheOnly` | OkHttp's synthetic 504: the server was not asked |
| `Malformed` | Not a usable Subsonic answer |

### Order of the checks

For an API answer, the first that applies wins:

1. The synthetic 504 of a cache-only request: `CacheOnly`.
2. A status that is not success: the Subsonic error in the body when its code is specific (10, 20, 30, 40 to 44, 50, 60, 70), else `Http`. Error 0 and unlisted codes give way to the status.
3. Success with no body or no wrapper: `Malformed`.
4. `status: ok`: `Ok`. The classifier does not check that the wanted part is there; that is the caller's rule.
5. `status: failed` with a code: by code. Without a code: `Malformed`.

An exception: cancellation is rethrown, a JSON error is `Malformed`, any other `IOException` is `Network`.

### No answer says "not supported"

A missing route, an error 0 with any wording or Gonic's "view not found" is just `Http`, `ServerError` or `NotFound`: a passing fault, a proxy or a missing item looks the same. Support is decided apart ([§8](#8-knowing-the-server)).

### The other readers of an answer

`ApiOutcome` is the newest reader, not the only one. Each of these answers one narrower question, and some predate the classifier:

| Helper | Where | Question it answers |
|---|---|---|
| `LoadOutcome` | `M/repository/` | Did this list load fail? (`isFailure`) Did the server answer at all? (`withoutList`) May the answer replace a saved copy? (`savable`) |
| `ListOutcome` | `M/repository/` | Podcast and share lists: a usable list, an answer without one, or no answer ([`OFFLINE_FIRST.md` 6.2](OFFLINE_FIRST.md#podcast-and-share-lists)) |
| `AssetLookup` | `M/repository/` | Is this album, artist, song or playlist found, gone, or unreachable? |
| `AlbumCacheFallback`, `ArtistCacheFallback`, `PlaylistCacheFallback` | `M/repository/` | Should this read fall back to the saved library? |
| `RatingAnswer` | `M/repository/` | Did the server really store this rating or play? |
| `RemoteResult` / `RemoteError` | `M/library/remote/` | The sync's own classification, with a stable code saved in `library_sync_state.last_error` |
| `SignInAnswer` / `SignInResult` | `S/auth/` | The result of a sign-in |
| `ServerErrors` | `M/diagnostics/` | The short text of a server log entry; also parses a failed answer for the classifier |

Many repository methods still read the response directly (`response.isSuccessful() && response.body() != null && …`) and stay silent on a failure.

## 8. Knowing the server

```mermaid
flowchart TB
    PING["ping + getOpenSubsonicExtensions<br/>(no-cache, network answers only)"] --> REF["ServerProfileRefresher"]
    REF --> STORE[("ServerProfileStore<br/>preferences file 'server_profiles',<br/>one JSON per server id")]
    RAW["A usable radio list, or a<br/>confirmed station write"] --> EV["AnswerEvidenceClassifier"]
    EV -->|"only Ok is recorded"| OC["OperationCapabilities.record"]
    OC --> STORE

    STORE --> Q1["OpenSubsonicExtensionsUtil.supports<br/>is this extension declared?"]
    STORE --> Q2["OperationCapabilities.state<br/>SUPPORTED, NOT_SUPPORTED or UNKNOWN"]
    STORE --> Q3["ServerPolicies.isActive<br/>does this server need a workaround?"]
    STORE --> Q4["TranscodeFormats.offered<br/>which formats can it produce?"]
    VERS["OperationVersions<br/>operation to the API version<br/>that introduced it"] --> Q2
    DOC["ServerPolicies<br/>documented unsupported operations"] --> Q2
```

### The profile

`ServerProfile` is what the app has learnt from one saved server: `openSubsonic`, `type`, `serverVersion`, `apiVersion`, the extensions with their versions, the operations it has answered `ok` (`supportedOperations`, per server version) and when it was last refreshed. An empty profile means "not OpenSubsonic, no extensions, nothing proven".

- **Stored** per server id in its own preferences file, so the settings backup can never export it.
- **Refreshed** by `ServerProfileRefresher`, started once per process by `LibraryRuntime`: one second after the active server changes, and then at each counted reconnect while no refresh has succeeded for its id, address and user. It is not on a timer.
- **A refresh without a usable `ping` changes nothing.** With a good `ping` and an unclear extensions answer, the `ping` facts are stored, the known extensions stay only for the same server version, and the next reconnect asks again.
- **Reset** where an edit makes the entry another library or account (`ServerRepository`). An edit that keeps the library keeps the profile. An answer asked for before the edit, or for another address or user, is dropped.

### Three questions asked of it

| Question | Asked through | Rule |
|---|---|---|
| Does the server declare this extension? | `OpenSubsonicExtensionsUtil` (`transcodeOffset`, `formPost`, `songLyrics`, version 1) | True only when the profile lists the extension with that version. Unknown means no |
| Does the server support this operation? | `OperationCapabilities.state(op)` | Table below. Unknown means "send it" |
| Does this server need a workaround? | `ServerPolicies.isActive(ruleId, profile)` | Section below |

### Deciding support

`ServerOperations.MANAGED` lists the operations that ask: the four internet radio operations; `getPodcasts`, `getNewestPodcasts`, `createPodcastChannel`, `deletePodcastChannel`, `deletePodcastEpisode`, `downloadPodcastEpisode`; `getShares`, `createShare`, `updateShare`, `deleteShare`; `startScan`, `getScanStatus`. Every other operation is always sent.

| State | Established only by | Never by |
|---|---|---|
| `NOT_SUPPORTED` | The API version gate (`OperationVersions`), or a server's documentation, declared as `ServerPolicyRule.documentedUnsupportedOperations`: it cites the official documentation and covers only that server type and the documented versions (`documentedFromVersion` to `documentedUntilVersion`; an unknown server version is not covered). None is declared today | A status, an error code or a message; one operation's answer for another |
| `SUPPORTED` | A live `ok` answer, recorded for the radio operations only: a usable radio list, or a confirmed station creation, edit or deletion (each for its own operation), for the server that was asked and its version | The API version |
| `UNKNOWN` | Everything else | |

Nothing negative is ever recorded. Negative records left by older versions are ignored and removed at first use. So an operation a server lacks is asked again each time. `AnswerEvidence` keeps only categories and codes, never a message. The rule: [ADR-007](decisions/ADR-007-servers-and-capabilities.md) (007-3).

### Server-specific behaviour lives in one place

`ServerPolicies` is the only code allowed to compare the server `type`; a test fails if any other file does. Each rule is data: an id, the server type, what the server does, the evidence, and whether it was confirmed on a running server. An unconfirmed rule is inactive by default. All sixteen rules are confirmed today:

| Rule | Server | Used for |
|---|---|---|
| `lms.random-songs-ignores-genre-years` | LMS | Random songs by genre or year: the phone's genre page and the Android Auto genre shuffle ask `getSongsByGenre` (the shuffle mixes it on the phone); a decade list keeps only the songs of its years found in the random sample the server returns, so on LMS a decade page can be shorter than the full list, or empty |
| `ampache.zero-valued-parameters-dropped` | Ampache | Playlist removals, ratings |
| `ampache.playlist-writes-set-visibility` | Ampache | [Which playlist edits wait for the user](OFFLINE_FIRST.md#the-visibility-of-a-playlist) |
| `ampache.create-playlist-refills-existing` | Ampache | Creating a playlist |
| `ampache.radio-station-needs-homepage-url` | Ampache | Saving a radio station |
| `ampache.own-playlists-marked-readonly` | Ampache | Which playlists are read-only |
| `navidrome.cover-art-accepts-bare-artist-id` | Navidrome | Artist covers |
| `lms.`, `ampache.`, `nextcloud-music.account-password-refused` | LMS, Ampache, Nextcloud Music | Sign-in hints |
| `navidrome.`, `gonic.`, `lms.`, `ampache.`, `nextcloud-music.transcode-formats` | All five | The transcoding formats the settings offer |
| `gonic.empty-podcast-lists-as-null` | Gonic | A list of podcast channels or newest episodes sent as `null` is an empty one. Asked with the `type` of the answer that holds the list, not of the stored profile, so it also holds before the first profile and in the HTTP cache ([which readers](OFFLINE_FIRST.md#podcast-and-share-lists)) |

A server that sends no `type` never activates a rule.

`ServerPolicies` also holds what is not a rule: the write policy of a playlist per server type, and that Navidrome and Gonic leave the `public` flag out of a private playlist.

## 9. Writes

- **A write is a GET**, like a read: `star`, `unstar`, `setRating`, `scrobble`, the playlist, radio, share, podcast and bookmark operations.
- **Three long writes can be a form POST:** `createPlaylist`, `updatePlaylist` and `savePlayQueue`. They repeat one parameter per song, so a long list makes a URL longer than many proxies accept. `WriteTransport` chooses per call: a form POST when the active server declares the `formPost` extension, else the GET. The service interface declares both variants. In the POST all parameters, credentials included, are in the body.
- **Never split.** A long write is one request: a playlist replaced in batches would not be atomic.
- **One request per attempt.** `OutboxWriteClient` follows no redirect and lets the HTTP client repeat nothing (also not after a 421); only an outbox makes another attempt. A 3xx reports the origin the `Location` points to (scheme, host and a non-default port only), so the active server gets the problem `AddressRedirects(origin)`. What each answer means: [`OFFLINE_FIRST.md` 7.5](OFFLINE_FIRST.md#75-how-an-answer-is-classified).
- **Offline writes** are not the client's job. Likes (`M/library/favorites`), plays (`M/library/plays`), ratings, bookmarks, shares, radio, podcast and queue changes (`M/library/outbox`) and playlist changes (`M/library/playlist`) go through their outboxes, which call the same endpoint clients when the server answers. A play is sent with its own `time`, which also makes every play URL unique, so it is never answered from the cache. See [`OFFLINE_FIRST.md` §7, "Writing data"](OFFLINE_FIRST.md#7-writing-data).

## 10. Media: URLs, not Retrofit

The Retrofit interface declares `stream` and `download`, but nothing calls them. Media is fetched by URL.

```mermaid
flowchart TB
    SUB["Session client<br/>getUrl() + getParams()"] --> F["MediaUrlFactory<br/>stream, download,<br/>transcodedDownload, cover"]
    F --> MU["MusicUtil<br/>stream and download URLs"]
    F --> CG["CustomGlideRequest<br/>cover URLs"]

    MU --> P["Player, streaming cache, in-app downloads<br/>Media3 data sources"]
    MU --> EX["Downloads to a folder<br/>HttpURLConnection"]
    CG --> GL["Glide<br/>IPv6StringLoader, its own OkHttp"]

    P --> G1["MediaResponseGuard"]
    EX --> G2["MediaAnswerCheck"]
    GL --> G2
    G1 --> SRV(("Server"))
    G2 --> SRV
```

### The URL

`MediaUrlFactory` is pure text building: the base address, the operation, the common parameters in a fixed order (`u`, `p`, `s`, `t`, `v`, `c`), the operation's own parameters, the id last. Every value is percent-encoded. The order is fixed because stored download URLs are reused: a completed download's as it is, an unfinished one's only for the same address and user. Media URLs carry the **stored** token pair, not a per-call one. A queued or failed download gets new credentials after a sign-in (`MediaUrlFactory.withCredentials`), and a new address after a server edit that keeps the library, only for its own address and user; its first URL stays its `customCacheKey`, the key the player finds the download by.

`TranscodeFormats.effective` decides the `format` to ask for: the user's choice when the server can produce it (the `*.transcode-formats` rules), the original file otherwise. The stored setting is never rewritten.

### Three HTTP stacks besides Retrofit

| Stack | Built in | Used for | Shares with the API client |
|---|---|---|---|
| Media3 data sources, over OkHttp | `DownloadUtil.getHttpDataSourceFactory` | Playback, the streaming cache, in-app downloads | Custom headers, client certificate, the server log |
| Glide's OkHttp | `IPv6StringLoader` | Covers | Custom headers, client certificate |
| `HttpURLConnection` | `ServerHeaders.openConnectionForActiveServer` | Downloads to a user folder | Custom headers, with redirects followed by hand |

None of them has the API client's interceptors: no reachability record, no API cache, no per-call salt.

The player's chain, from the outside in: `MediaResponseGuard` → `ServerLogDataSource` → Media3's OkHttp data source. Internet radio has its own factory and passes through none of this.

The redirect rule for songs and downloads is `MediaRedirects` ([ADR-004](decisions/ADR-004-server-and-account-isolation.md), 004-5).

### An error sent as a song

Servers answer a missing song with HTTP 200 and an XML or JSON error, sometimes typed `audio/mpeg`. `MediaResponseGuard` reads at most the first 512 bytes, asks `ApiOutcomeClassifier.classifyMedia`, and fails the open when they are not media, so the error never reaches the player, the cache or a download. `MediaAnswerCheck` is the same check as a pure function for the stacks that do not use Media3. An error 0, whatever its words, is not a final refusal ([`OFFLINE_FIRST.md` §8.2](OFFLINE_FIRST.md#82-downloads)).

## 11. The operations

63 operations are declared, in 13 Retrofit interfaces under `S/api/`:

| Group | Operations |
|---|---|
| `system` | `ping`, `getLicense`, `getOpenSubsonicExtensions` |
| `browsing` | `getMusicFolders`, `getIndexes`, `getMusicDirectory`, `getGenres`, `getArtists`, `getArtist`, `getAlbum`, `getSong`, `getVideos`, `getVideoInfo`, `getArtistInfo`, `getArtistInfo2`, `getAlbumInfo`, `getAlbumInfo2`, `getSimilarSongs`, `getSimilarSongs2`, `getTopSongs` (by name, and by id with the `topSongsByArtistId` extension) |
| `albumsonglist` | `getAlbumList`, `getAlbumList2`, `getRandomSongs`, `getSongsByGenre`, `getNowPlaying`, `getStarred`, `getStarred2` |
| `searching` | `search3` |
| `playlist` | `getPlaylists`, `getPlaylist`, `createPlaylist`, `updatePlaylist`, `deletePlaylist` |
| `mediaretrieval` | `stream`, `download`, `getLyrics` |
| `open` | `getLyricsBySongId` |
| `mediaannotation` | `star`, `unstar`, `setRating`, `scrobble` |
| `bookmarks` | `getPlayQueue`, `savePlayQueue`, `getBookmarks`, `createBookmark`, `deleteBookmark` |
| `podcast` | `getPodcasts`, `getNewestPodcasts`, `refreshPodcasts`, `createPodcastChannel`, `deletePodcastChannel`, `deletePodcastEpisode`, `downloadPodcastEpisode` |
| `internetradio` | `getInternetRadioStations`, `createInternetRadioStation`, `updateInternetRadioStation`, `deleteInternetRadioStation` |
| `sharing` | `getShares`, `createShare`, `updateShare`, `deleteShare` |
| `medialibraryscanning` | `startScan`, `getScanStatus` |

A text search finds no caller for `getVideos`, `getVideoInfo`, `getLicense`, `getNowPlaying`, and the Retrofit `stream` and `download`.

`ProfileService` (inside `ServerProfileRefresher.kt`) declares `ping` and `getOpenSubsonicExtensions` a second time, with other headers: both send `no-cache`. `SystemService.ping` sends `no-cache, no-store`, and its `getOpenSubsonicExtensions` sends no header. So the profile's own `ping` is still stored, and the refresher refuses a stored answer.

## 12. How the app uses the client

Two styles live side by side:

| | Repositories (`M/repository/`, Java) | Library layer (`M/library/`, Kotlin) |
|---|---|---|
| Client | The session client, asked for at each call | A client built from the `server` row |
| Call | `enqueue(new Callback<ApiResponse>() {…})` | `awaitResponse()` in a coroutine |
| Result | A `MutableLiveData` filled on success; a failure often leaves it empty, sometimes reported through a `Consumer<Boolean>` | `RemoteResult<T>`: a value or a classified `RemoteError` |
| Seam for tests | Constructor parameters on some repositories | `LibraryApi`, an interface over the endpoint clients |
| Cancellation | Not handled | Cancelling the coroutine cancels the HTTP call |

The session client is asked for in 33 files. Most uses are in the repositories: `SongRepository` (22), `PlaylistRepository` (17), `ArtistRepository` (10), `AlbumRepository` (8). Outside them: the three library repositories and the sync factory, the player service (`BaseMediaService`, `BaseSessionCallback`), the media URL builders, the sign-in and server screens, the LAN receiver and two maintenance helpers (`DownloadRepair`, `AlbumArtistBackfill`).

View models and fragments do not call the endpoint clients; they go through a repository.

## 13. Other HTTP clients in the app

These are not part of the Subsonic client and share nothing with it:

| Client | File | Talks to |
|---|---|---|
| `RadioBrowserClient` | `M/radiobrowser/` | radio-browser.info, with its own Retrofit, a `User-Agent` and fail-over across four mirrors |
| `UpnpControlPoint` | `M/upnp/` | UPnP devices on the local network |
| `LanReceiverService` | `M/lan/` | Another phone running the app; it also uses the session client for the songs it is told to play |

## 14. Tests

- **Unit tests**, under `T/java/com/gesaracino/cithara/subsonic/`, for every part: `auth`, `protocol`, `profile`, `media`, `models`, `lyrics`, `utils`, the cache key and the log redaction.
- **Contract tests** (`…/subsonic/contract/`): one request test per group, plus `ParseAllFixturesTest`, which parses every recorded answer.
- **Recorded answers** in `T/resources/subsonic/`: 3,291 files, one folder per server version (`navidrome-0.64.2`, `gonic-0.23.0`, `lms-3.82.0`, `ampache-8.4.0`, `nextcloud-music-3.3.1`) and one for the specification (`spec-dfbfccf`). `ServerPolicyEvidenceTest` fails for a confirmed rule whose fixtures do not show what the rule says.
- **Real servers.** `tools/api-compat/` starts the five servers in Docker; the workflow `.github/workflows/server-integration.yml` runs the integration suites against them every Monday and on request. It never runs on a push. The suites send every request through a relay on the same computer (`LiveRoute`), which can also lose or delay an answer, and ask for songs with a client of their own, not with the player.

## 15. Where to look

| To change or understand | Start in |
|---|---|
| The HTTP stack, timeouts, interceptor order | `S/RetrofitClient.kt` |
| The common parameters, the address | `S/Subsonic.java`, `S/SubsonicPreferences.java` |
| Who owns the session client | `M/App.java` (`getSubsonicClientInstance`, `refreshSubsonicClient`) |
| An operation's parameters | `S/api/<group>/XxxService.java` and `XxxClient.java` |
| Sign-in and the password fallback | `S/auth/SignInNegotiator.kt`, `M/repository/SystemRepository.java` |
| The HTTP cache and the per-call salt | `S/utils/CacheUtil.java`; the one `Cache` object: `S/RetrofitClient.kt` |
| What an answer means | `S/protocol/ApiOutcome.kt`, `ApiOutcomeClassifier.kt` |
| Extensions and operation support | `S/profile/`, `S/capability/`, `M/util/OpenSubsonicExtensionsUtil.java` |
| A server-specific workaround | `S/profile/ServerPolicies.kt` |
| Long writes | `S/protocol/WriteTransport.kt` |
| Media URLs and the media guard | `S/media/`, `M/util/MusicUtil.java`, `M/util/DownloadUtil.java` |
| Custom headers, client certificate | `M/util/ServerHeaders.kt`, `M/util/ClientCertManager.kt` |
| The sync's use of the client | `M/library/remote/` |
| Reachability and the offline state | `M/core/network/` |
| The server log | `M/diagnostics/` |

## 16. Limits to know

These are facts about the current code, not proposals.

1. **Many OkHttp clients.** Each endpoint client builds its own `RetrofitClient`, so one `Subsonic` owns up to 13 OkHttp clients, each with its own connection pool. The session client is rebuilt on every sign-in. The getters of `Subsonic` are not locked, so two threads can each build a client, and one is then a spare. The podcast getter is locked: a pull asks for both podcast lists from two threads at once, and without the lock each would usually build a client of its own.
2. **The cache directory is the root of the app's cache folder**, shared with other caches; this is why the one-time clear uses `evictAll()` and never deletes the directory.
3. **A static session client.** It is a static field of `App`, built from the preferences. For a moment during sign-in it can belong to another server than the active server id; the sync avoids it for that reason.
4. **Headers and certificate belong to the session.** Custom headers are only sent to the signed-in server's own addresses, and the client certificate is one process-wide setting. A client built for another saved server does not get that server's own.
5. **The API version is fixed.** Every request sends `v=1.16.1`; the server's own version is used only to skip operations it is too old for.
6. **Credentials travel in the URL** of every GET, media URLs included. Only the three form POSTs keep them out of it.
7. **The 60-second online cache rule is not installed.** The offline rule is; see section 6.
8. **The HTTP cache answers without a network, and for the network-only reads of `STORED_READ_OPERATIONS` while the server is marked unreachable.** Online it also answers a plain read from a copy the server called fresh. It is separate from the saved copies in Room; every other read fails when the server alone is down.
9. **Several readers of an answer.** `ApiOutcome` is the single classifier, but `LoadOutcome`, `AssetLookup`, the cache-fallback helpers, `RemoteError` and direct `response.isSuccessful()` checks coexist with it. Many repository loads still stay silent on a failure.
10. **An operation a server lacks is not learnt** unless its API version or documentation says so: it is asked again each time.
11. **Two styles of call.** Java callbacks on the main thread in the repositories, coroutines in the library layer. Only the second cancels its HTTP call.
12. **Declared, not called.** `getVideos`, `getVideoInfo`, `getLicense`, `getNowPlaying`, and the Retrofit `stream` and `download`.
13. **Legacy flags are still written.** The refresher keeps writing the old global `open_subsonic` preferences for one release; `OpenSubsonicExtensionsUtil` no longer reads them.
14. **What the HTTP cache does not promise.**
    - While one answer for an address is still being read, another for the same address is not stored. The stored one can be the older (observed in a test).
    - An entry is kept under the address and user name, not under the saved server. Editing or deleting a server removes nothing: the entry stays until it is evicted or replaced, and the same address and user name read it again (observed in a test).
    - If the system or the user empties the cache folder while the app runs, requests still succeed (observed in a test). The open cache then works without its journal until the process ends or OkHttp writes the journal anew. What it stores in that time is found after the next start only if the journal is written anew before the process ends (the loss observed in a test, the rewrite read in the OkHttp source).
15. **LMS: a decade's song list can be shorter than the decade's songs, or empty.** The server ignores the year filter of random songs; the app keeps the matching songs of a sample ([upstream issue](../api/upstream-issues/lms-1-random-songs-filters.md)).
16. **Podcast episodes saved on the phone use `download`.** LMS refuses it for an episode, so none can be saved there. Nextcloud Music redirects to the podcast's own site, so the phone must reach that site.
