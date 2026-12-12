# Draft upstream bug reports (not filed)

Six draft bug reports for the server projects. They are based on behaviour observed on running servers on 2026-11-26 and 2026-11-27. They have not been filed yet.

Each file is ready to paste into the project's issue form: the first line is the title, the rest is the body. Credentials appear only as placeholders.

Some evidence documents that the reports cite are internal and are not published in this repository.

| # | Project | Title | File |
|---|---|---|---|
| 1 | Ampache | Subsonic API: parameters whose value is `0` are dropped | [ampache-1-zero-valued-parameters.md](ampache-1-zero-valued-parameters.md) |
| 2 | Ampache | Subsonic API: `createInternetRadioStation` and `updateInternetRadioStation` fail without `homepageUrl` | [ampache-2-radio-homepage-url.md](ampache-2-radio-homepage-url.md) |
| 3 | Ampache | Subsonic API: `readonly` is `true` on every user playlist, including the caller's own | [ampache-3-playlist-readonly.md](ampache-3-playlist-readonly.md) |
| 4 | LMS | Subsonic API: `getRandomSongs` ignores `genre`, `fromYear` and `toYear` | [lms-1-random-songs-filters.md](lms-1-random-songs-filters.md) |
| 5 | Gonic | Subsonic API: `scrobble` with `submission=false` increases the play count | [gonic-1-now-playing-counts-as-play.md](gonic-1-now-playing-counts-as-play.md) |
| 6 | Gonic and Ampache | `getAlbumList2` `type=byYear` ignores the direction of the year range | [byyear-gonic-ampache.md](byyear-gonic-ampache.md) (one part per project) |

Evidence: the recorded answers in the app repository, `app/src/test/resources/subsonic/<server>-<version>/<operation>/quirk-*.json` (credentials replaced by placeholders), and the rules in `app/src/main/java/com/gesaracino/cithara/subsonic/profile/ServerPolicies.kt`.
