<p align="center">
  <img src="docs/images/icon.png" alt="Cithara icon" width="112">
</p>

<h1 align="center">Cithara</h1>

<p align="center">
  A native Android music player for the library you host yourself.
</p>

<p align="center">
  <a href="https://github.com/tetherless-labs/cithara/actions/workflows/ci.yml"><img src="https://github.com/tetherless-labs/cithara/actions/workflows/ci.yml/badge.svg" alt="CI status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0--only-4b6b9c" alt="GPL-3.0-only license"></a>
</p>

## What is Cithara?

The cithara was an ancient Greek stringed instrument—so yes, the name may be a little on the nose for a music app.

Cithara is an open-source client for Subsonic and OpenSubsonic music servers, designed and built natively for Android. It gives a self-hosted library the polished, familiar experience of a modern streaming app while keeping the catalogue, the server, and the listening choices under your control.

It is built natively for Android and designed around real-world use: unreliable connections, more than one server, large libraries, downloaded music, Android Auto, casting, and the small details that make an app pleasant every day.

## Why this Project?

I wanted a music server at home so I could manage my own collection without giving up the convenience I had grown used to with Spotify and YouTube Music. That also meant finding an Android app that felt just as effortless on a phone.

I tried several free and paid clients. Some were capable, but none quite matched the experience I wanted. I eventually found an open-source app with a thoughtfully designed interface and a strong foundation, yet I still missed a finer level of polish, dependable offline use, and an Android Auto experience built with the same care as the phone app.

Cithara grew out of that need: a player that makes a self-hosted music library feel at home on Android, whether the server is next to you or temporarily out of reach.

## Screenshots

<p align="center">
  <img src="docs/images/screenshots/home-1.png" alt="Discovery and Continue listening on Home" width="176">
  <img src="docs/images/screenshots/home-2.png" alt="Starred tracks, albums, and artists on Home" width="176">
  <img src="docs/images/screenshots/library-1.png" alt="Library overview with music sections" width="176">
  <img src="docs/images/screenshots/library-2.png" alt="Albums catalogue in the Library" width="176">
</p>

<p align="center"><sub>Discovery and Continue listening · Starred music · Library · Albums</sub></p>

<p align="center">
  <img src="docs/images/screenshots/search-results.png" alt="Grouped music search results" width="176">
  <img src="docs/images/screenshots/player.png" alt="Now Playing screen with album artwork and playback controls" width="176">
  <img src="docs/images/screenshots/downloads-1.png" alt="Downloads grouped by album" width="176">
  <img src="docs/images/screenshots/downloads-2.png" alt="Downloads grouped by artist" width="176">
</p>

<p align="center"><sub>Search · Now Playing · Downloads by album · Downloads by artist</sub></p>

## Highlights

### Your library, even when the server is not

- Browse saved albums, artists, favourites, playlists, genres, play history, and recently used sections offline.
- Keep each server's library, playlists, favourites, and history isolated from every other server.
- Queue likes, ratings, playlist changes, plays and other changes while offline and send them when the correct server is available again.
- Refresh the active library in the background without starting playback or downloading music.
- Play downloaded tracks without a connection and reuse fully cached streams when possible.

### Built for listening

- Gapless playback, ReplayGain, pre-amplification, clipping prevention, and built-in or external equalizers.
- Search, playlists, genres, decades, music folders, podcasts, internet radio, and multi-library filtering.
- Lyrics, sleep timer, play queue editing, Instant Mix, scrobbling, transcoding, and configurable streaming cache.
- Internal downloads or an external music folder, with Wi-Fi-only downloads and retry support.
- A configurable home screen shaped by listening history, recent releases, discovery, and randomness—not an advertising algorithm.

### At home and on the road

- Android Auto browsing, voice search, queues, downloads, mixes, and configurable tabs in the Full build.
- Chromecast support in the Full and Play builds.
- UPnP/DLNA playback and local-network remote playback.
- Separate home and away server addresses, optional client certificates, and per-server HTTP headers.

### Private by design

Cithara contains no ads or analytics SDKs. It connects to the music servers you configure and, only when you use the feature, to the public Radio Browser directory. See the [Privacy Policy](PRIVACY_POLICY.md) for the complete data-flow description.

## Server compatibility

Cithara speaks Subsonic API 1.16.1 and uses OpenSubsonic extensions when a server declares them. Automated fixtures and integration suites cover:

- Navidrome
- Gonic
- Lightweight Music Server (LMS)
- Ampache
- Nextcloud Music

Other Subsonic-compatible servers may work, but their behaviour can differ.

## Editions

| Edition | Application ID | Distribution | Google integrations |
| --- | --- | --- | --- |
| Play | `com.gesaracino.cithara.play` | Google Play app bundle or build from source | Android Auto and Chromecast |
| Full | `com.gesaracino.cithara` | Build from source | Android Auto and Chromecast |
| Libre | `com.gesaracino.cithara.libre` | Build from source (F-Droid-compatible) | None |

Full and Libre are not offered for download: build them from source (see below). The Play edition is distributed through Google Play and includes a seven-day free trial, counted from installation. When the trial ends, playback and new downloads stay locked until you unlock Cithara with a one-time Google Play purchase, from the prompt or from the About page. Your library, settings, backups and sign-out remain available while it is locked. The Full and Libre editions have no trial and no lock. The full source code for every edition is published under GNU GPL v3 so anyone can inspect, build, or modify the app independently. Libre excludes proprietary Google integrations; Full and Play include the Google-enabled components.

## Build from source

Requirements:

- JDK 21
- Android SDK 37 with Build Tools 36.1.0
- Git

The Gradle wrapper provides the remaining build tooling:

```bash
git clone https://github.com/tetherless-labs/cithara.git
cd cithara
./gradlew assembleFullDebug
```

The APK is written to `app/build/outputs/apk/full/debug/`.

Useful checks:

```bash
./gradlew check
./gradlew testFullDebugUnitTest
./gradlew lintFullDebug
```

See the [regression coverage](docs/testing/REGRESSION_COVERAGE.md) for the tests of each architecture decision, and [`tools/api-compat/README.md`](tools/api-compat/README.md) for the test servers and device tests.

## Documentation

- [Offline-first architecture](docs/architecture/OFFLINE_FIRST.md)
- [API client architecture](docs/architecture/API_CLIENT_ARCHITECTURE.md)
- [Android Auto messages](docs/architecture/ANDROID_AUTO_MESSAGES.md)
- [Architecture decisions](docs/architecture/decisions/README.md)
- [CI/CD architecture](docs/architecture/CI_CD_ARCHITECTURE.md)
- [Regression coverage](docs/testing/REGRESSION_COVERAGE.md)
- [Changelog](CHANGELOG.md)

## Contributing

Issues are welcome: bug reports, feature requests, and testing reports. Open them at [github.com/tetherless-labs/cithara/issues](https://github.com/tetherless-labs/cithara/issues).

Changes to the code are made by the maintainer. Pull requests from outside the project are not accepted.

A good issue includes:

1. The user-visible problem and the behaviour you expected.
2. The Cithara version and edition (Full, Libre, or Play).
3. Your device model and Android version.
4. The steps to reproduce the problem.

Please never include real server credentials, private addresses, or personal library data in issues, logs, or screenshots.

To report a security problem, follow [SECURITY.md](SECURITY.md). Do not open a public issue for it.

## License and source obligations

Cithara is distributed under the [GNU General Public License version 3](LICENSE). It is derived from GPL-licensed software, so the same licence continues to apply to the complete work.

The licence text, source history, and existing copyright notices are intentionally retained. If you distribute a modified APK or app bundle, you must also provide the corresponding source code under GPL-3.0 and preserve the applicable notices. This summary is practical guidance, not a replacement for the licence itself.

Copyright belongs to the respective contributors recorded in the source files and repository history.

Third-party components, such as FFmpeg, the Inter font and the libraries Cithara uses, keep their own licences. They are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Credits & Upstream

**Cithara** is a fork of **[Tempus](https://github.com/eddyizm/tempus)** by **@eddyizm**, which in turn is a fork of **[Tempo](https://github.com/CappielloAntonio/tempo)** by **@CappielloAntonio**.

All projects in this lineage are distributed under the **GNU General Public License v3.0 (GPL-3.0)**. Many thanks to @CappielloAntonio and to @eddyizm for their foundational work.

Cithara's version numbers continue from the Tempus version it was forked from. 4.33.0 is Cithara's first release, and it does not correspond to the Tempus release with the same number.
