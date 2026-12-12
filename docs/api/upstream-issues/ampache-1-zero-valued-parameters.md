Subsonic API: parameters whose value is `0` are dropped (`songIndexToRemove=0`, `rating=0`, `position=0`, `songCount=0`, `size=0`)

### Environment
- Ampache 8.4.0, Docker image `ampache/ampache:8.4.0`, Subsonic / OpenSubsonic API
- Requests as `GET /rest/<operation>?u=<user>&t=<token>&s=<salt>&v=1.16.1&c=<client>&f=json&...`

### What happens
A request parameter whose value is `0` is treated as if it had not been sent. The Subsonic API defines `0` as a valid value for each of these:

| Request | Expected | Actual |
|---|---|---|
| `updatePlaylist?playlistId=<id>&songIndexToRemove=0` | the first song of the playlist is removed | `status: ok`, nothing is removed (with `songIndexToRemove=0&songIndexToRemove=2`, only index 2 is removed) |
| `setRating?id=<song id>&rating=0` | the rating is removed (the API: "0 means remove the rating") | error 10 "Required parameter is missing." |
| `createBookmark?id=<song id>&position=0` | a bookmark at the start of the song | error 10 "Required parameter is missing." |
| `search3?query=<text>&songCount=0&albumCount=0&artistCount=0` | no results of each kind | the default amounts (7 songs returned in our test library; `songCount=3` returns 3) |
| `getRandomSongs?size=0` | no songs | the default size (10 songs) |

### Steps to reproduce
1. Create a playlist with three songs.
2. `GET /rest/updatePlaylist?playlistId=<id>&songIndexToRemove=0&<auth>`: answer `ok`.
3. `GET /rest/getPlaylist?id=<id>&<auth>`: the first song is still there.
4. `GET /rest/setRating?id=<song id>&rating=0&<auth>`: error 10.

### Likely cause
The Subsonic request parser keeps a parameter only when its value is truthy, so the string `"0"` is lost before the handler sees it: `SubsonicApiApplication.php`, around line 451 at tag 8.4.0.

### Suggested fix
Test whether the parameter is present (`isset` / `array_key_exists`), not whether its value is truthy.

### Impact on clients
A client cannot remove the first song of a playlist (it has to replace the whole list with `createPlaylist?playlistId=...`), cannot clear a rating, and cannot bookmark position 0.
