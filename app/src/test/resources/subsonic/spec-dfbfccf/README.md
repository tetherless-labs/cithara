# Specification examples (OpenSubsonic, commit dfbfccf)

JSON examples copied from the public OpenSubsonic API specification, repository
`opensubsonic/open-subsonic-api`, commit `dfbfccf427c2dd33f6a9effd68a5de427c2aec83` (2026-11-13,
"chore(deps): update Hugo, Docsy, npm dependencies and GitHub Actions (#296)"), read from
`raw.githubusercontent.com` at that commit. The commit was reachable, so every `specRef` names the
file at `dfbfccf`.

Each fixture's `response.body` is the example of the endpoint page's **OpenSubsonic** JSON tab,
copied verbatim (the values are not adapted; only the layout is). The request is the one Cithara
sends, with credential placeholders (see `../README.md`). Format and loader: `../README.md`.

Used by `BrowsingModelsParsingTest` (TEST-009), `UserDataModelsParsingTest` (TEST-010) and the
parse-all test (TEST-013).

| Fixture | Specification file (under `content/en/docs/`) | Models it exercises |
|---|---|---|
| `getIndexes/example.json` | `Endpoints/getindexes.md` | Indexes, Index, Artist, Child |
| `getMusicDirectory/example.json` | `Endpoints/getmusicdirectory.md` | Directory, Child |
| `getMusicFolders/example.json` | `Endpoints/getmusicfolders.md` | MusicFolder |
| `getGenres/example.json` | `Endpoints/getgenres.md` | Genre |
| `getArtists/example.json` | `Endpoints/getartists.md` | ArtistsID3, ArtistID3 |
| `getAlbumList2/example.json` | `Endpoints/getalbumlist2.md` | AlbumList2, AlbumID3 |
| `getStarred2/example.json` | `Endpoints/getstarred2.md` | Starred2, ArtistID3, AlbumID3, Child |
| `search3/example.json` | `Endpoints/search3.md` | SearchResult3, ArtistID3, AlbumID3, Child |
| `getArtistInfo2/example.json` | `Endpoints/getartistinfo2.md` | ArtistInfo2 |
| `getAlbumInfo/example.json` | `Endpoints/getalbuminfo.md` | AlbumInfo |
| `getSimilarSongs/example.json` | `Endpoints/getsimilarsongs.md` | SimilarSongs, Child |
| `getTopSongs/example.json` | `Endpoints/gettopsongs.md` | TopSongs, Child |
| `getScanStatus/example.json` | `Endpoints/getscanstatus.md` | ScanStatus |
| `getSong/example.json` | `Endpoints/getsong.md` | Child (all OpenSubsonic fields) |
| `ping/ok.json` | `Endpoints/ping.md` | not part of TEST-009; adapted (version 1.16.1), written by TEST-003 |
| `getPlaylists/example.json` | `Endpoints/getplaylists.md` | Playlists, Playlist (TEST-010) |
| `getPlaylist/example.json` | `Endpoints/getplaylist.md` | PlaylistWithSongs, Playlist, Child (TEST-010) |
| `createPlaylist/example.json` | `Endpoints/createplaylist.md` (first tab, since 1.14.0) | PlaylistWithSongs, Child (TEST-010) |
| `getBookmarks/example.json` | `Endpoints/getbookmarks.md` | Bookmarks, Bookmark, Child (TEST-010) |
| `getPlayQueue/example.json` | `Endpoints/getplayqueue.md` | PlayQueue, Child (TEST-010) |
| `getPodcasts/example.json` | `Endpoints/getpodcasts.md` | Podcasts, PodcastChannel (TEST-010) |
| `getNewestPodcasts/example.json` | `Endpoints/getnewestpodcasts.md` | NewestPodcasts, PodcastEpisode (TEST-010) |
| `getInternetRadioStations/example.json` | `Endpoints/getinternetradiostations.md` | InternetRadioStations, InternetRadioStation (TEST-010) |
| `getShares/example.json` | `Endpoints/getshares.md` | Shares, Share, Child (TEST-010) |
| `createShare/example.json` | `Endpoints/createshare.md` | Shares, Share, Child (TEST-010) |
| `getLyrics/example.json` | `Endpoints/getlyrics.md` | Lyrics (TEST-010) |
| `getLyricsBySongId/example.json` | `Endpoints/getLyricsBySongId.md` (Version 1 tab) | LyricsList, StructuredLyrics, Line (TEST-010) |
| `getOpenSubsonicExtensions/example.json` | `Endpoints/getopensubsonicextensions.md` | OpenSubsonicExtension (TEST-010) |
| `ping/error-mechanism-unsupported.json` | `Responses/error.md` (OpenSubsonic tab), wrapped in the failed `subsonic-response` | the error envelope: status, Error (TEST-010); adapted layout |

TEST-010 (`UserDataModelsParsingTest`) added the thirteen examples and the error fixture from `getPlaylists`
down. They record the request Cithara sends today, so their `request.query.v` is `1.16.1` (the
client's `API_MAX_VERSION`); the TEST-009 examples above them still record `1.15.0` (FU-40, not
edited).

Points about the TEST-010 examples:

- `getShares` and `createShare` hold `secret={{secret}}` where the specification's share address
  has a secret: the parse-all test (AT-07) refuses a credential-shaped value in a fixture, and a
  `secret` parameter is one. This is the only value changed in those two answers.
- `getPodcasts`: the specification's example lists, under `channel`, an entry with the fields of an
  episode (`parent`, `streamId`, `channelId`, ...) next to a channel in error. It is kept as it is.
- `getPodcasts` and `getNewestPodcasts` write numbers and booleans as strings (`"isDir": "false"`,
  `"year": "2015"`).
- The specification has no whole-answer example of a failed `subsonic-response`: `Responses/error.md`
  shows the `error` element only (an OpenSubsonic one with code 42 and a `helpUrl`, a Subsonic one
  with code 40). The error fixture puts the OpenSubsonic element into a failed answer (the same
  envelope fields as the other examples), under `ping` because any operation can fail; the 40 case
  is written inline in the test.
- `getLyrics` records the request the specification shows (`artist` and `title`), which is also what
  Cithara sends (`SongRepository.getLyrics`). The `getLyricsBySongId` example is the **Version 1**
  one (what Cithara asks for: it sends no `enhanced`); the version 2 shape is exercised inline.
- The `createPlaylist` page has a second JSON example (before 1.14.0: an answer without the
  playlist); it is not copied.

Points worth knowing:

- The `Responses/*.md` pages hold fragments (and, for `AlbumID3`, `AlbumID3WithSongs` and
  `searchResult3`, JSON that is not valid), so the endpoint pages, which show a whole
  `subsonic-response`, are the source.
- `getIndexes` writes numbers and booleans as strings (`"track": "7"`, `"isDir": "false"`) and
  sends the single artist of its second index group as an object (`"artist": {...}`), not as a
  one-element array: the shape the original Subsonic JSON writer gave a list of one.
- `getIndexes/example.json` is kept verbatim and needs FU-35 (tolerant list reading) to parse as a whole: until then the app cannot read its single-object `artist` (TEST-013 must allow for this).
- `getMusicFolders` writes the folder ids as numbers.
- `getalbuminfo` has a note text that ends in the middle of a sentence, as in the specification.
