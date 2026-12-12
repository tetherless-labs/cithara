Subsonic API: `scrobble` with `submission=false` increases the play count

### Environment
- gonic v0.23.0, Docker image `sentriz/gonic:v0.23.0`, Subsonic API
- Requests as `GET /rest/<operation>?u=<user>&t=<token>&s=<salt>&v=1.16.1&c=<client>&f=json&...`

### What happens
The Subsonic API describes `scrobble` with `submission=false` as a "now playing" notification, and `submission=true` as a finished play. gonic counts both as a play, so a client that reports "now playing" and then the play counts every listen twice:

| Step | Request | `playCount` of the song afterwards |
|---|---|---|
| 1 | `getSong?id=<id>` (never played) | absent |
| 2 | `scrobble?id=<id>&submission=false` | 1 |
| 3 | `scrobble?id=<id>&submission=true` | 2 |

The same calls also update the user's play time and "last played", which feed `getAlbumList2` `type=frequent` and `type=recent`.

### Expected
`submission=false` does not change the play count, play time or "last played"; only `submission=true` does. Forwarding "now playing" to Last.fm and ListenBrainz stays as it is.

### Likely cause
The local statistics are updated before `submission` is looked at: `server/ctrlsubsonic/handlers_common.go`, line 93 (statistics) and line 124 (where `submission` is used), and lines 752 to 768, at tag v0.23.0.
