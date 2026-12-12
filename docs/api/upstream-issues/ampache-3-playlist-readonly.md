Subsonic API: `readonly` is `true` on every user playlist, including the caller's own

### Environment
- Ampache 8.4.0, Docker image `ampache/ampache:8.4.0`, OpenSubsonic API (`playlists` extension, `readonly` field)
- Requests as `GET /rest/getPlaylists?u=<user>&t=<token>&s=<salt>&v=1.16.1&c=<client>&f=json`

### What happens
In OpenSubsonic, a playlist's `readonly` tells the client that the current user cannot change the playlist, so the client can hide its edit actions. Ampache sends a value that does not follow who may write:

| Playlist, as seen by its caller | `readonly` sent | Can the caller change it? |
|---|---|---|
| The caller's own playlist, private | `true` | yes: `updatePlaylist` answers `ok` and applies the change |
| The caller's own playlist, public | `true` | yes |
| Another user's public playlist | `true` | no: `updatePlaylist` and `deletePlaylist` answer error 50 "User is not authorized for the given operation." |
| A system smart playlist (owner `System`) | `false` | not tried |

So `readonly` is `true` on everything a user created, the caller's own playlists included, and `false` only on the system playlists.

### Steps to reproduce
1. As user A, `createPlaylist?name=Mine&songId=<id>`.
2. `getPlaylists` as user A: the playlist `Mine` has `"owner":"A","readonly":true`.
3. `updatePlaylist?playlistId=<id>&songIdToAdd=<id>` as user A: `ok`, and the song is added.

### Expected
`readonly: false` for the playlists the caller may change (their own), `true` for those they may not (other users' playlists and, if they cannot be edited, the system smart playlists).

### Likely cause
`OpenSubsonic/Handler/PlaylistHandler.php`, lines 191 to 225 at tag 8.4.0 (where the playlist entries are built).

### Impact on clients
A client that follows `readonly` hides the edit actions on all of a user's own playlists; a client has to ignore `readonly` on Ampache and compare `owner` with the signed-in user instead.
