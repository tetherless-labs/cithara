# Draft upstream bug reports (not filed)

Draft bug reports for the server projects. Reports 1 to 6 are based on behaviour observed on running servers on 2026-11-26 and 2026-11-27; reports 7 and 8 on the transcoding variants of the real-server suites (2026-12-18); entry 9 records a limitation already fixed upstream. None has been filed.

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
| 7 | Ampache | Subsonic API: with transcoding configured, `download` and `stream?format=raw` send a transcoded file and answer ranges with 200 | [ampache-4-raw-download-with-transcoder.md](ampache-4-raw-download-with-transcoder.md) |
| 8 | Nextcloud Music | Subsonic API: a byte range on a transcoded `stream` is answered 416, and `transcodeOffset` is not declared | [nextcloud-1-transcoded-stream-seeking.md](nextcloud-1-transcoded-stream-seeking.md) |
| 9 | Ampache | 8.4.0 ignores a lower-case `range` header (HTTP/2); fixed in 8.5.0. A known limitation, not a report to file | [ampache-5-lowercase-range-header.md](ampache-5-lowercase-range-header.md) |

Evidence: the recorded answers in the app repository, `app/src/test/resources/subsonic/<server>-<version>/<operation>/quirk-*.json` (credentials replaced by placeholders), and the rules in `app/src/main/java/com/gesaracino/cithara/subsonic/profile/ServerPolicies.kt`.
