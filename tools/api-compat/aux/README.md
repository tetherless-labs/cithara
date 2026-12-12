# Auxiliary services: podcast feed and radio stream (DOCKER-013)

Started with `tools/api-compat/up.sh aux`, stopped with `down.sh aux`, wiped with `reset.sh aux --yes` (deletes `.data/aux`). `run-integration.sh` starts it after every server (`up.sh aux`), waits for it with `wait-aux.sh`, collects its logs into `results/<date>/<server>/aux/` and stops it first (`down.sh aux`, then the server). Needs the dataset (`dataset/generate.sh`) and the generator image (`dataset/generate.sh image`, tag `cithara-test-dataset-gen:1`, or set `AUX_FFMPEG_IMAGE` in `.env`): ffmpeg comes from that image, nothing else is pulled besides the nginx and Icecast images pinned in `compose.yaml`.

| Service | Image | Role |
|---|---|---|
| `feed-prep` | dataset generator image | one-shot: cuts three 4-minute episodes from the 12-minute track `t-long-01` (stream copy) and renders `feed.xml` from `feed/feed.xml.template` into `.data/aux/feed/` (git-ignored) |
| `feed` | `nginx:1.30.8` by digest | serves `feed.xml` (`application/rss+xml`) and `episode-1.mp3` to `episode-3.mp3` (`audio/mpeg`, Range requests answered) |
| `radio` | `libretime/icecast:2.5.0` by digest | Icecast, mount `/test.ogg` |
| `radio-source` | dataset generator image | ffmpeg loops `t-long-01` in real time into `/test.ogg` as Ogg Vorbis, reconnecting when Icecast is not ready (`icecast-source.sh`) |

## Addresses

| From | Feed | Episode | Radio |
|---|---|---|---|
| Inside the network (server containers) | `http://feed/feed.xml` | `http://feed/episode-1.mp3` | `http://radio:8000/test.ogg` |
| The host | `http://127.0.0.1:4631/feed.xml` | `http://127.0.0.1:4631/episode-1.mp3` | `http://127.0.0.1:4632/test.ogg` |
| The emulator | `http://10.0.2.2:4631/feed.xml` | `http://10.0.2.2:4631/episode-1.mp3` | `http://10.0.2.2:4632/test.ogg` |

Ports are `FEED_PORT` and `RADIO_PORT` in `.env`.

The enclosure URLs inside `feed.xml` use the host name `feed` (`AUX_FEED_BASE_URL`, default `http://feed`), because the servers fetch episodes from inside the network, where only the service name resolves. A server's podcast channel is created with the feed URL `http://feed/feed.xml`. The emulator and the phone never fetch the enclosures: they play the server's own copy after the server has downloaded the episode (Gonic: `downloadPodcastEpisode`). The radio URL is the exception: the client plays it itself, so a radio station in Cithara uses the emulator or host address above.

## Notes

- The `feed` service closes the connection after every answer (`keepalive_timeout 0` in `feed/nginx.conf`): LMS 3.82.0 downloads an episode with Wt's HTTP client in streaming mode, which ignores `Content-Length` and waits for the end of the stream, so over a kept-open connection it timed out after 5 s ("Failed to download podcast episode") with every byte received. After changing `nginx.conf`, run `down.sh aux` and `up.sh aux` (data stays) so that the container reads the file.
- Nextcloud Music 3.3.1 refuses local feed addresses unless `allow_local_remote_servers` is set (the Nextcloud init script's job, not this folder's).
- Test-only Icecast passwords default to `cithara-test-source`, `-relay` and `-admin`; override with `ICECAST_SOURCE_PASSWORD`, `ICECAST_RELAY_PASSWORD`, `ICECAST_ADMIN_PASSWORD` in `.env`. The published ports are bound to `BIND_ADDRESS` (127.0.0.1 by default).
- Titles and text of the feed are invented; the audio is generated tones.
- On Linux, `feed-prep` runs as root, so `.data/aux/feed` can be root-owned: `reset.sh aux` may then need sudo (the same limit as for the other servers' data).
