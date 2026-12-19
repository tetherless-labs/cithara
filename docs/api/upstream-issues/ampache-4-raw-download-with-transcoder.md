Subsonic API: with transcoding configured, `download` and `stream?format=raw` send a transcoded file, not the original, and answer byte ranges with 200

### Environment
- Ampache 8.4.0, Docker image `ampache/ampache:8.4.0`, Subsonic / OpenSubsonic API
- Transcoding configured as the installer's own ffmpeg template: `transcode_cmd = ffmpeg`, `encode_target = mp3`, `transcode_flac = allowed` (also m4a, mpc, ogg, wav); the user's `transcode` preference is "default"
- Requests as `GET /rest/<operation>?u=<user>&t=<token>&s=<salt>&v=1.16.1&c=<client>&...`

### What happens
With that configuration, the original file can no longer be fetched through the Subsonic API:

| Request (a FLAC song) | Expected | Actual |
|---|---|---|
| `download?id=<id>` | the original file ("Downloads a given media file. Similar to stream, but this method returns the original media data without transcoding"), with the size the song lists | an MP3 (`audio/mpeg`) of another size (a song listed at 121,014 bytes comes as 160,709 bytes) |
| `stream?id=<id>&format=raw` | the original file (`format=raw` disables transcoding) | an MP3 |
| `download?id=<id>` with `Range: bytes=1000-1099` | `206 Partial Content` with `Content-Range`, as for an original file | `200` with the whole transcoded file |

Without the transcoding configuration, the same requests return the original file and honour ranges.

### Steps to reproduce
1. Configure transcoding with the installer's ffmpeg template (`transcode_cmd`, `encode_target = mp3`, `transcode_flac = allowed`).
2. `GET /rest/download?id=<a FLAC song>&<auth>`: the answer is `audio/mpeg`, and its length differs from the song's `size`.
3. `GET /rest/stream?id=<the same song>&format=raw&<auth>`: also MP3.

### Expected
`download` and `stream?format=raw` return the original file whatever the transcoding settings, as the Subsonic API describes them.

### Impact on clients
A client that downloads for offline use stores a lossy MP3 instead of the original. Size checks against the listed `size` fail, and an interrupted download cannot be resumed with a range request.

Evidence: the real-server suite `INTEG023` run with `AMPACHE_TRANSCODE=1` (test environment `tools/api-compat`), cases `aDownloadIsTheOriginalFileOnAmpacheWithATranscoder`, `rawWithNoLimitIsTheOriginalFileOnAmpacheWithATranscoder`, `aDownloadAnswersByteRangesOnAmpacheWithATranscoder`, `everySongOfAnAlbumIsDownloadedOnAmpacheWithATranscoder` (expected failures, finding F-12).
