# Pinned versions of the test environment

Generated from the `versions.env` file of each server folder and from the pinned images in `proxy/compose.yaml`, `aux/compose.yaml` and `dataset/Dockerfile`. Do not edit by hand: change the source file, then regenerate:

```sh
tools/api-compat/collect.sh --versions > tools/api-compat/versions.md
```

`diff <(tools/api-compat/collect.sh --versions) tools/api-compat/versions.md` shows whether the committed file is current. Procedure for moving to a newer version: "Updating a server version" in [README.md](README.md).

## Server images

| Server | Variable | Image | Tag | Digest | Source |
|---|---|---|---|---|---|
| navidrome | `NAVIDROME_IMAGE` | `deluan/navidrome` | `0.64.2` | `sha256:38dc2727bfcfd5ede290f8ada114fc90368146f265ae4701ddddbcbe2a44ee52` | `servers/navidrome/versions.env` |
| gonic | `GONIC_IMAGE` | `sentriz/gonic` | `v0.23.0` | `sha256:7b2298d905149ecb7e57cdd3bf7a40082758b9bda2e24454b41c17c99bf25e8f` | `servers/gonic/versions.env` |
| lms | `LMS_IMAGE` | `epoupon/lms` | `3.82.0` | `sha256:f05b37d6297e1dcbd1270bf1e17e5c35e6553b0406f3dd2afcadfc3751237d5e` | `servers/lms/versions.env` |
| ampache | `AMPACHE_IMAGE` | `ampache/ampache` | `8.4.0` | `sha256:6f5f6cb9108ede8aaa62b044a633040951af1757f80fed81c8f3ce653a5b41da` | `servers/ampache/versions.env` |
| nextcloud | `NEXTCLOUD_IMAGE` | `nextcloud` | `34.0.6-apache` | `sha256:82f16a4729bf5246782960824d9a5a1d48d9aa0ad36beae2f42d3ad7c6843646` | `servers/nextcloud/versions.env` |
| nextcloud | `NEXTCLOUD_DB_IMAGE` | `mariadb` | `11.8.9` | `sha256:e1d5495f445654134f226f55a41ce0da227116f6f27f283101f405c794d841fc` | `servers/nextcloud/versions.env` |

## Other pinned values of the server folders

| Server | Variable | Value |
|---|---|---|
| nextcloud | `NEXTCLOUD_MUSIC_VERSION` | `3.3.1` |
| nextcloud | `NEXTCLOUD_MUSIC_URL` | `https://github.com/nc-music/music/releases/download/v3.3.1/nc-music-3.3.1.tar.gz` |
| nextcloud | `NEXTCLOUD_MUSIC_SHA256` | `d8d1a5e12bdeb4630c82071c863babe3baec041698edbb75b445b53e3ef755ea` |

## Images pinned in the compose files and the generator

| Used by | Image | Digest | Source |
|---|---|---|---|
| proxy | `nginx:1.30.8` | `sha256:54d32270ba0c72499b8ffb13e5a013ff82f64d4410d3b63b4583c5fa500b6f04` | `proxy/compose.yaml` |
| aux | `nginx:1.30.8` | `sha256:54d32270ba0c72499b8ffb13e5a013ff82f64d4410d3b63b4583c5fa500b6f04` | `aux/compose.yaml` |
| aux | `libretime/icecast:2.5.0` | `sha256:e3aef0155786a2035d7bd5db78b16a19409902f07c9b9384ac1f62e118ccc517` | `aux/compose.yaml` |
| dataset generator (base) | `debian:bookworm-slim` | `sha256:e67eeead736ff7bbe258ef088bff683635c561b1fcfefad0806c1df4ab49ce0e` | `dataset/Dockerfile` |
