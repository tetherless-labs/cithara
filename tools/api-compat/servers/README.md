# Server folders

One folder per server under `tools/api-compat/servers/`: `navidrome`, `gonic`, `lms`, `ampache`, `nextcloud`. A server is added by creating its folder; no shared file is edited. The scripts in the parent folder (`up.sh`, `down.sh`, `reset.sh`, `logs.sh`) find a server by its folder name and take that name, or `all`, as argument. `proxy` and `aux` (feed and radio) are the same idea, in `tools/api-compat/proxy/` and `tools/api-compat/aux/`.

## Files of a server folder

| File | Content | Task |
|---|---|---|
| `compose.yaml` | The server's services; image pinned by tag and digest | DOCKER-004 to DOCKER-010 |
| `server.env` | Plain `KEY=value` facts for the runners: base URL, Subsonic path, account names (no secrets) | same |
| `versions.env` | Image tag and digest, one variable per image | same |
| `init.sh` | Creates accounts and secrets, triggers the scan. Idempotent | same |
| `wait.sh` | Waits until the server answers its liveness check | same |

Variants are extra files in the same folder (for example `compose.ffmpeg.yaml`).

## How the scripts use them

`up.sh navidrome` runs `docker compose --project-name cithara-test -f compose.base.yaml -f servers/navidrome/compose.yaml up -d`. Docker Compose v2 is required.

- The project folder is `tools/api-compat/`. Relative paths in a server's `compose.yaml` resolve from there, not from the server folder: use `./dataset/out/music:/music:ro`.
- Before calling Compose, the scripts export `.env` (or `.env.example` when `.env` does not exist) and the `versions.env` of every selected server. Reference them as `${VAR}` in `compose.yaml`. `versions.env` holds `NAVIDROME_IMAGE=repo:tag@sha256:...`, and `compose.yaml` says `image: ${NAVIDROME_IMAGE}`. Prefix every variable of a server with its name in capitals, because several servers can be loaded together. Files are read as shell: plain `KEY=value`, quote values with spaces.
- `DATA_ROOT` is exported as an absolute path. A server keeps its state under `${DATA_ROOT}/<server>/` with bind mounts, so `reset.sh <server>` (stop, then delete that folder) gives a clean start.
- Do not declare a network. Every service joins `subsonic-test` through the default network of `compose.base.yaml`.
- Publish ports as `"${BIND_ADDRESS}:${NAVIDROME_PORT}:4533"`, using the ports of `.env.example`. Never 4533 on the host: it belongs to a real Navidrome.

Each service repeats these two blocks, because Compose files cannot share YAML anchors:

```yaml
    logging:
      driver: json-file
      options:
        max-size: "10m"
        max-file: "3"
    labels:
      com.cithara.api-compat: "true"
      com.cithara.server: navidrome
```

## `init.sh` and `wait.sh`

- Both exit 0 on success and non-zero with a message on failure, and are safe to run twice.
- `init.sh` writes generated credentials to `tools/api-compat/.secrets/<server>.env` (git-ignored). Scripts print variable names, never values.
- `wait.sh` polls the liveness endpoint of the server and gives up after a timeout.
- Neither script is called by `up.sh`; the order is `up.sh`, `wait.sh`, `init.sh`, then the generic readiness check of DOCKER-011 (`wait-ready.sh`).
- **`down.sh` does not keep everything.** It keeps the folders under `.data/`, but Navidrome's SQLite database is on a tmpfs (servers/navidrome/compose.yaml) and is lost when its container is removed. So run `init.sh` after every `up.sh`, for every server: it skips what exists and recreates what is gone (for Navidrome: the accounts and the scan; the generated `.secrets/navidrome.env` is replaced). Only `docker compose restart` keeps Navidrome's database.

## Port plan (host side)

| Group | Ports |
|---|---|
| Servers: Navidrome, Gonic, LMS, Ampache, Nextcloud | 4601 to 4605 |
| Proxy, HTTP | 4611 to 4615 |
| Proxy, HTTPS (test CA) | 4621 to 4625 |
| Podcast feed, radio stream | 4631, 4632 |

All are variables in `.env.example`.
