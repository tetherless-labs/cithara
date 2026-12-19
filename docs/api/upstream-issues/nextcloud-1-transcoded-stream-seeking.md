Subsonic API: a byte range on a transcoded `stream` is answered 416, and `transcodeOffset` is not declared, so a transcoded stream cannot be sought

### Environment
- Nextcloud 34.0.6 with Music 3.3.1, `ffmpeg` installed in the server's image (Music then transcodes in `stream`), Subsonic / OpenSubsonic API
- Requests as `GET /index.php/apps/music/subsonic/rest/<operation>?u=<user>&p=enc:<hex>&v=1.16.1&c=<client>&...` (Music refuses token authentication)

### What happens
| Request | Expected | Actual |
|---|---|---|
| `stream?id=<a FLAC song>&format=opus&maxBitRate=64` with `Range: bytes=1000-1099` | `206 Partial Content`, or `200` with the whole stream (a server may ignore a range, RFC 9110 §14.2) | `416 Range Not Satisfiable` |
| `getOpenSubsonicExtensions` | `transcodeOffset` declared if `timeOffset` is supported on transcoded streams | not declared |

A player therefore has no documented way to start a transcoded stream at a position: neither a byte range nor `timeOffset`.

### Expected
Either honour or ignore the range (`206` or `200`), as for an original file; `416` only when the range is really unsatisfiable. Or declare `transcodeOffset` and honour `timeOffset`.

### Impact on clients
Seeking in a transcoded song fails or must restart the stream from the beginning.

Evidence: the real-server suite `INTEG023` run with `NEXTCLOUD_VARIANT=ffmpeg` (test environment `tools/api-compat`), case `aTranscodedStreamCanBeSoughtByARangeOrByTimeOffset` (open finding F-13) and `aRangeOnATranscodedStreamIsHonouredIgnoredOrRefusedConsistently`.
