# API compatibility test environment

Real Navidrome, Gonic, LMS, Ampache and Nextcloud Music servers in Docker, with one generated music library, so that Cithara's API client and app can be tested against the real servers from the JVM, the emulator and a phone. Everything here is test-only: invented music, throw-away accounts, no real address or credential.

This README is the procedure. Per-folder details are in the READMEs it links, and are not repeated.

Note: scripts and comments in this folder sometimes cite internal design and evidence documents (`docs/api/plans/…`, `docs/api/evidence/…`). These are not part of the public repository. This README and the scripts themselves are the reference.

| Folder or file | What it is | More |
|---|---|---|
| `dataset/` | The shared library: specification, expected counts, generator | [dataset/README.md](dataset/README.md) |
| `servers/<server>/` | One folder per server: compose file, pinned version, `init.sh`, `wait.sh` | [servers/README.md](servers/README.md) |
| `proxy/` | nginx in front of the five servers, HTTP and HTTPS with a test CA | [proxy/README.md](proxy/README.md) |
| `aux/` | Podcast feed and radio stream for the podcast and radio suites | [aux/README.md](aux/README.md) |
| `faultproxy/` | Fault injection for emulator checks: a loopback proxy with rules (latency, stall, HTTP status, Subsonic error, redirect) and a script for the emulator's network rules | "Fault injection" below |
| `up.sh` `down.sh` `reset.sh` `logs.sh` | Start, stop, wipe, read logs (share `lib.sh`) | below |
| `wait-ready.sh` | Is the server really ready? Sign-in plus album and song counts | below |
| `wait-aux.sh` | Are the podcast feed and the radio stream of `aux/` answering? | below |
| `collect.sh` | Copy logs and facts into `results/`, with credentials filtered | below |
| `versions.md` | Every pinned version, generated | [versions.md](versions.md) |
| `.env`, `.data/`, `.secrets/`, `results/`, `dataset/out/` | Local, generated, git-ignored | below |

## Prerequisites

| Need | Why |
|---|---|
| Docker with Compose v2 (2.23.1 or newer: Navidrome's inline configuration file) | everything runs in containers; checked with Docker 29.9 and Compose 5.6 |
| `curl`, `jq` | every script |
| `openssl` | Navidrome and Ampache `init.sh` |
| `sqlite3`, `uuidgen` | LMS `init.sh` (it seeds the API keys into LMS's database) |
| `shasum` or `sha256sum`, and `md5` or `md5sum` | Nextcloud `init.sh`, `wait-ready.sh` |
| `ruby` | only `dataset/check-spec.rb` |
| `python3` | `run-integration.sh` (the expected-results check, `expected_results.py`; standard library only) |
| `shellcheck` | only when you change a script |
| Free disk and memory | the dataset is 26 MB; a laptop runs one or two servers at a time, `all` wants 8 GB free |

Scripts work with the bash 3.2 of macOS and with Linux. The first `init.sh` of Nextcloud downloads the Music app's release archive from GitHub once (2.4 MB, SHA-256 checked, cached under `.data/cache/nextcloud/`); everything else comes from Docker Hub, pinned by digest. Nothing else reaches the internet: init scripts switch off update checks, Last.fm and the like.

Ports 4601 to 4632 must be free. Never 4533: that is the developer's own Navidrome, which these scripts never touch (compose project `cithara-test`, container names `cithara-test-*`).

## Quick start: a ready Navidrome

From the repository root. The scripts read `.env` when it exists and `.env.example` otherwise, so the defaults work without a copy; `cp tools/api-compat/.env.example tools/api-compat/.env` only if you want to change ports or addresses. A variable already set in the shell wins over those files (`AMPACHE_TRANSCODE=1 servers/ampache/init.sh`, `BIND_ADDRESS=0.0.0.0 ./up.sh ...`).

```sh
cd tools/api-compat
docker ps --filter name=cithara-test --format '{{.Names}}'   # nothing: someone else's stack would be listed here
./dataset/generate.sh                    # about 15 s on arm64; builds the generator image the first time
./up.sh navidrome                        # starts the container
./servers/navidrome/wait.sh              # "navidrome ready (liveness HTTP 200) after 1 s"
./servers/navidrome/init.sh              # accounts, secrets, scan; about 5 s
./wait-ready.sh navidrome                # ends with "navidrome: READY after 2 s: albums 21, songs 663, equal to the expected counts"
```

Navidrome is now at `http://127.0.0.1:4601` (host), `http://10.0.2.2:4601` (emulator). Then, to leave:

```sh
./collect.sh navidrome                   # logs and facts into results/<date>/navidrome/
./down.sh navidrome                      # removes the container
./reset.sh navidrome --yes               # also deletes .data/navidrome; without --yes it asks first
```

The same five steps work for the other servers; only the names change (`up.sh gonic`, `servers/gonic/wait.sh`, ...). Times observed on an arm64 laptop with the images already pulled:

| Server | `wait.sh` after `up.sh` | `init.sh` | Remarks |
|---|---|---|---|
| Navidrome | 1 s | 5 s | |
| Gonic | 5 s (includes the scan at start) | 3 s | |
| LMS | 1 s | 8 s | `init.sh` stops and starts the container once |
| Ampache | 26 s | 12 s | slowest start; `init.sh` runs `wait.sh` itself |
| Nextcloud Music | 49 s (use `wait.sh --liveness`: the plain form needs the secrets that `init.sh` writes) | 41 s | first run only; a second `init.sh` takes 1 s and does nothing |

## Commands

All run from `tools/api-compat/` (they also work from anywhere by path). Targets: `navidrome gonic lms ampache nextcloud proxy aux`, and `all` for every target that has a compose file. Exit status is 0 on success, 1 on an error, 2 on a usage error.

| Command | Effect |
|---|---|
| `dataset/generate.sh [verify\|image]` | Generates `dataset/out/` (music and `manifest.json`). `verify` regenerates elsewhere and compares |
| `up.sh <target>` | `docker compose up -d` for the target (builds the Nextcloud variant on first use) |
| `servers/<server>/wait.sh [seconds]` | Waits for the container's liveness check; needs no credentials |
| `servers/<server>/init.sh` | Creates accounts, writes `.secrets/<server>.env`, scans the library. Idempotent. **Run it after every `up.sh`** (see below) |
| `wait-ready.sh <server> [--timeout s] [--details]` | Sign-in with the test account, then album and song counts equal to the manifest after the server's adjustments in `dataset/expected.yaml`. Exit 0 ready, 1 not ready, 2 configuration error |
| `wait-aux.sh [--timeout s]` | After `up.sh aux`: `feed-prep` has exited 0, `feed.xml` and the radio stream answer on `FEED_PORT` and `RADIO_PORT` (default timeout 60 s). Exit 0 ready, 1 not ready (it says which part), 2 configuration error |
| `logs.sh <target> [docker compose logs options]` | Live container logs, **unfiltered**: read them, do not save them (use `collect.sh`) |
| `collect.sh <target\|all> [folder]` | Filtered logs and facts into a folder; see "Logs and results" |
| `collect.sh --versions` | Prints `versions.md` |
| `down.sh <target>` | Stops and removes the containers |
| `reset.sh <target> [--yes]` | `down.sh` plus deleting `.data/<target>`. Asks for `yes` unless `--yes` |
| `run-integration.sh <server\|all> [--keep] [--record]` | The whole sequence for one server or the five in turn: `up.sh <server>`, `up.sh aux` (podcast feed and radio stream, which the podcast and radio cases need; started and stopped with every server), `wait.sh`, `init.sh`, `wait-aux.sh` (at most 60 s, else the run stops before Gradle with "the aux services did not start"), `wait-ready.sh`, `up.sh proxy` and a wait of at most 60 s for the server's proxy port (its port + 10: the nginx proxy that `INTEG024ProxySuite` needs; a proxy that does not start fails the run as an infrastructure problem before Gradle), the Gradle gate (`-PserverIt=<server>`), ledger, JUnit XML, HTML report and filtered logs into `results/<date>/<server>/` (the aux logs in its `aux/` sub-folder), then `down.sh proxy`, `down.sh aux` and `down.sh <server>` unless `--keep` (all three stay up). Exit 1 on any failure that is not an open finding, and on an unexpected skip or a missing case (the expected-results list `expected-results/<label>.tsv`, see "Expected results of the integration runs"). Refuses to start while `cithara-test` containers run |
| `ci-emulator.sh start [--allow-macos] \| check [--allow-macos] \| stop` | A throw-away headless `google_apis` x86_64 test emulator (AVD `cithara_ci`, port 5560, never 5554) built with `sdkmanager`, `avdmanager` and `emulator` only, for the weekly offline suite; `start` prints its serial after a readiness check (`check` runs only that check on the running emulator; `stop` first saves the run's sanitized ANR and crash events). Refuses to start or check on macOS unless `--allow-macos` or `CI_EMULATOR_ALLOW_MACOS=1`. See "The offline subset (CI)" below |
| `run-e2e.sh <server> <serial> [--class <fqcn> \| --package <pkg>] [--annotation <fqcn>] [--role <ROLE>] [--keep] [--reuse] [--fault-proxy] [--host-harness] [--strict-skips]` | The end-to-end (instrumented, UI Automator) suites of the app against one server on one emulator (E2E-020). `--annotation <fqcn>` runs only the cases tagged with that annotation (the instrumentation argument `annotation`; excludes `--class`; the offline subset is `com.gesaracino.cithara.e2e.support.OfflineSuite`). `--fault-proxy` starts `faultproxy/faultproxy.py` for the run with the server of the run as its explicit upstream (the port of `CLIENT_BASE_URL`; never 4533), waits for its control port, stops it when the run ends (also on failure), keeps its log as `faultproxy.log` and takes the emulator's fault rules out at the end; see "End-to-end suites that need the fault proxy" below. `--host-harness` starts `e2e-host-harness.sh` for the four host-assisted cases (see "Host harness" below). The serial is mandatory and never `emulator-5554`; `ANDROID_SERIAL` is always set. Fresh mode: `up.sh`, `wait.sh`, `init.sh`, `wait-ready.sh`, `./gradlew connectedFullDebugAndroidTest` (default package `com.gesaracino.cithara.e2e`, account role `USER`; the role's name is passed to the device as the instrumentation argument `e2eRole`, so that cases that depend on what the account may do, such as the radio writes that are administrator-only on Navidrome, Gonic and Ampache, know it), then results into `results/<date>/<server>-e2e/`: JUnit XML, `skip-ledger.tsv`, `logcat-filtered.txt` (app and test tags, no query strings), a screenshot after a failure, the server log through `collect.sh`, `summary.txt`; then `down.sh` unless `--keep`. `--reuse`: the server is already up and READY (checked with `wait-ready.sh`): no up, init or down, and running containers are no reason to refuse. `SECRETS_DIR` (default `.secrets`; only with `--reuse`) and `MANIFEST_FILE` for a worktree that has neither. The raw per-test logcat files are deleted from `app/build` on exit, and the results are searched for secrets at the end. `--strict-skips` makes any case skipped with the category "needs configuration" (no root, no fault proxy, ...: a broken setup, read from the category column of `skip-ledger.tsv`) fail the run and names those cases and their reasons in the summary; skips of other categories (for example "unsupported": Navidrome has no podcasts; the other categories are "capability not declared" and "not applicable") stay skips; `--annotation` implies it. On an `emulator-NNNN` serial, whatever the way the run ends (also an interrupt or a failure), the exit trap runs `emulator-rules.sh <serial> rules-off` (a warning when there is no root) and `cmd connectivity airplane-mode disable`, with or without `--fault-proxy`; never on another serial. Exit 0 passed, 1 a failure, a leak or a "needs configuration" skip under `--strict-skips`, 2 usage or configuration error |
| GitHub Actions workflow `Server integration` (`.github/workflows/server-integration.yml`, INTEG-040) | Also runs on its own every Monday at 03:17 UTC (a schedule, on the default branch): all five servers, one runner each (`fail-fast` off, so one failing server does not stop the others), stock servers (no variant) and exclusive mode on (each job has its own runner and starts its own server on fresh data, so nothing else shares it and the cases that need the server to themselves run every week); one artifact per server as below. Started by hand: Actions tab, `Server integration`, Run workflow, choose `server` (`all`, `navidrome`, `gonic`, `lms`, `ampache`, `nextcloud`; `all` starts the same five runners as the schedule, each with its own job, artifact and summary, using the chosen `variant` and `exclusive` for every server). Optional `variant` (Ampache with `AMPACHE_TRANSCODE=1`, Nextcloud with `NEXTCLOUD_VARIANT=ffmpeg`; no effect on the others) and `exclusive` (default on: `CITHARA_IT_EXCLUSIVE=true`, for the cases that need the server to themselves). On an `ubuntu-latest` runner it generates the dataset and makes one call of `run-integration.sh <server>`; nothing is stored in repository secrets, the accounts are generated by `init.sh` and registered with the log masking. It uploads the artifact `integration-results-<server>` (`nextcloud-ffmpeg`, `ampache-transcode` for the variants), kept 30 days: `skip-ledger.tsv`, `junit/`, `html/`, `gradle.log`, the filtered server logs and facts of `collect.sh` (the aux logs in `aux/`), and `summary.txt` (also shown on the run's summary page); never `.secrets/` or `.data/`. The job fails like the runner does (exit 1: a failure that is not an open finding). One run per server at a time. Measured duration (run of 2026-12-14, cold Gradle build): 5.6 to 8.6 minutes per server job (LMS the shortest, Ampache the longest), about 37 runner-minutes for the five; the ffmpeg variant adds its image build; limit 90 minutes |

Order for one server: `up.sh`, `wait.sh`, `init.sh`, `wait-ready.sh`. For Nextcloud the first `wait.sh` is `wait.sh --liveness`.

**Run `init.sh` after every `up.sh`.** `down.sh` removes containers but keeps `.data/`, except that Navidrome's SQLite database lives on a tmpfs (SQLite failed on a Docker Desktop bind mount) and is lost with the container. After `down.sh navidrome`, `up.sh navidrome`, `wait-ready.sh` stops with "the test account does not sign in (... error 40)"; `init.sh` creates the accounts and scans again (and writes new credentials). For the other servers `init.sh` finds everything in place and does nothing (Nextcloud and LMS: about 1 s), so the habit is free. `docker compose restart` keeps Navidrome's database. See [servers/README.md](servers/README.md).

### Variants

| Variant | How | Notes |
|---|---|---|
| Nextcloud with ffmpeg (Music transcodes in `stream`) | `NEXTCLOUD_VARIANT=ffmpeg` in `.env` or in the shell, then use the same scripts: `NEXTCLOUD_VARIANT=ffmpeg ./up.sh nextcloud`, `NEXTCLOUD_VARIANT=ffmpeg servers/nextcloud/init.sh`, and the same value for `down.sh`, `reset.sh`, `logs.sh`, `collect.sh` | The first start builds a local image from the pinned one (a few minutes, downloads a Debian package). Switching needs no reset: data stays in `.data/nextcloud`. `collect.sh` then shows the image `cithara-test/nextcloud-ffmpeg:local` (its base is `NEXTCLOUD_IMAGE` in `servers/nextcloud/versions.env`). Details: `servers/nextcloud/compose.ffmpeg.yaml` |
| Ampache with transcoding | `AMPACHE_TRANSCODE=1` in `.env` or in the shell (`AMPACHE_TRANSCODE=1 servers/ampache/init.sh`; the shell wins), then `servers/ampache/init.sh` again | `0` turns it off again; no reset and no new scan. Listed in `.env.example`. Every `init.sh` run also keeps sharing (preference `share`) on and a podcast catalogue `podcasts` in place, so `createShare` and `createPodcastChannel` (ADMIN) work |
| Reverse proxy, HTTP and HTTPS | `up.sh proxy` (with the servers running, or before them: a server that is down answers 502) | [proxy/README.md](proxy/README.md): port map, limits, certificates, CA install |
| Podcast feed and radio | `up.sh aux` (needs `dataset/generate.sh` first) | [aux/README.md](aux/README.md): addresses inside the network and from the emulator |

## Ports

All on `BIND_ADDRESS` (default `127.0.0.1`), all variables in `.env`.

| Target | Port | Address on the host |
|---|---|---|
| Navidrome | 4601 | `http://127.0.0.1:4601` |
| Gonic | 4602 | `http://127.0.0.1:4602` |
| LMS | 4603 | `http://127.0.0.1:4603` |
| Ampache | 4604 | `http://127.0.0.1:4604` |
| Nextcloud Music | 4605 | `http://127.0.0.1:4605/index.php/apps/music/subsonic` |
| Proxy, HTTP, same order | 4611 to 4615 | |
| Proxy, HTTPS (test CA), same order | 4621 to 4625 | `https://127.0.0.1:4621` ... |
| Podcast feed, radio stream | 4631, 4632 | `/feed.xml`, `/test.ogg` |

The address a user types in Cithara is `CLIENT_BASE_URL` in `.secrets/<server>.env`; the client adds `/rest`.

## Credentials

- Every `init.sh` writes `.secrets/<server>.env` (git-ignored, mode 600): `KEY='value'` lines, sourceable by bash. Keys: `SERVER`, `SERVER_VERSION`, `CLIENT_BASE_URL`, and per account `<ROLE>_USER`, `<ROLE>_SECRET` (what Cithara's password field takes: password, LMS API key, Ampache Subsonic password, Nextcloud API password) and `<ROLE>_AUTH` (`token` or `legacy`), with ROLE `ADMIN`, `USER`, `SPECIAL` or `LIMITED`. Which accounts exist on which server: design section 11.
- Passwords are random and new after every `reset.sh`. Only `cithara-special` has a fixed, test-only password (the text of the encoding tests).
- **Never print a secret**: no `cat`, `echo`, `set -x`, `curl -v`, and no request line with `u`, `p`, `t`, `s` or `apiKey` in a query. The scripts print variable names, never values. To use one, `. .secrets/navidrome.env` inside a script and pass the variable on, preferably in a request body or on a `curl --config -` pipe, as `wait-ready.sh` does.
- Passwords of the Nextcloud database and admin are in `.data/nextcloud/secrets/`; the test CA key is in `.secrets/proxy/`. Test-only, and equally never printed.
- Icecast's test passwords are the defaults named in [aux/README.md](aux/README.md).

## What the test accounts meet on each server

Facts that end-to-end and integration cases depend on, each with the account role it concerns.

| Server | Fact | What the tests do |
|---|---|---|
| LMS, Gonic | Podcast writes (`createPodcastChannel`, `deletePodcastChannel`, `deletePodcastEpisode`, `downloadPodcastEpisode`) are administrator only: an ordinary account (`USER`) gets Subsonic error 50, "not authorized". This is a permission refusal; an authentication failure is error 40 or HTTP 401 and is a different case | `E2E016Test` is role-aware (`ServerExpectation.podcastWriters`): as `--role ADMIN` the add, list, delete and play cases verify success; as `--role USER` the add case verifies the refusal (the row refused after one request, the person told, no channel on the server) and the cases that need a channel put on the server by the case itself are "not applicable". Run both roles |
| LMS 3.82.0 | The server-side episode download `downloadPodcastEpisode` works (as ADMIN). The file download `download` refuses the stream id of a podcast episode with HTTP 400 and Subsonic error 10 ("required parameter 'id' is missing") although `id` is sent; `stream` accepts the same id and `download` accepts a song. The specification describes the `id` of `download` as a file obtained from `getMusicDirectory`, and the `streamId` of an episode as the id "used for streaming": it does not say that `download` takes it | `E2E016Test#aDownloadedEpisodePlaysOffline` (saving an episode on the phone) is skipped on LMS with the category "unsupported" (`downloadsPodcastEpisodeFiles`) |
| Ampache 8.4.0 | It refuses a podcast feed on a private address and has no setting for it, so the feed of `aux/` cannot be added | The cases that need a channel are skipped with the category "needs configuration". The two `INTEG026Suite` cases that save an episode on the phone run when the environment variable `CITHARA_IT_PUBLIC_PODCAST_FEED` names a public feed; it is unset by default and no feed is proposed here. A skip says that the case is open, not that it passed |
| Nextcloud Music | Libraries are per account. `servers/nextcloud/init.sh` copies and scans the dataset for both test accounts, `ADMIN` and `USER` | the cases that need music run with either `--role` |

## Reaching the servers from Android

`localhost` on a device is the device, never the computer.

### Emulator

`10.0.2.2` is the host's loopback as the emulator sees it, so the ports above work unchanged (checked from inside `cithara_mig37` on 2026-11-25 with an unauthenticated request to each server).

| Server | Address in Cithara | HTTPS through the proxy |
|---|---|---|
| Navidrome | `http://10.0.2.2:4601` | `https://10.0.2.2:4621` |
| Gonic | `http://10.0.2.2:4602` | `https://10.0.2.2:4622` |
| LMS | `http://10.0.2.2:4603` | `https://10.0.2.2:4623` |
| Ampache | `http://10.0.2.2:4604` | `https://10.0.2.2:4624` |
| Nextcloud Music | `http://10.0.2.2:4605/index.php/apps/music/subsonic` | `https://10.0.2.2:4625/index.php/apps/music/subsonic` |

Cithara allows cleartext and treats `10.0.2.2` as a local address, so on API 37 the local-network permission is asked (the tests grant it). Always pass `-s <serial>` to `adb`: the user's own emulator or phone may be attached.

### HTTPS and the test CA

Cithara trusts user-installed CAs, so the proxy's certificate works once `.secrets/proxy/ca.crt` is installed on the device as a CA certificate (the device needs a screen lock). Steps for the emulator (`adb -s <serial> push`, then Settings > Security > Install a certificate) and the phone are in [proxy/README.md](proxy/README.md), "Install the test CA on Android". The certificate covers `localhost`, `127.0.0.1`, `10.0.2.2` and `ADVERTISED_HOST`.

### A phone on the same network (documented, not tried here)

Ask before using the phone, restore it afterwards, and never accept a consent prompt on the user's behalf. Then:

1. Find the computer's LAN address (macOS `ipconfig getifaddr en0`, Linux `hostname -I`).
2. In `.env`: `ADVERTISED_HOST=<that address>` and `BIND_ADDRESS=0.0.0.0`. The ports are then open to the whole network: use a trusted network and switch back to `127.0.0.1` afterwards.
3. Apply it: `down.sh` and `up.sh` for each running target (the proxy reissues its certificate for the new address and keeps its CA), and run `servers/nextcloud/init.sh` again so that Nextcloud's trusted domains include the address.
4. Open the ports in the host firewall (4601 to 4605 for HTTP, 4611 to 4615 and 4621 to 4625 through the proxy). macOS: System Settings > Network > Firewall > Options, allow incoming connections for Docker. Linux: `sudo ufw allow 4601:4605/tcp` or `sudo firewall-cmd --add-port=4601-4605/tcp` (Docker's own rules may already let published ports through). Windows: an inbound Defender rule for the same ports.
5. In Cithara use `http://<address>:4601` and so on. If it does not connect: the phone is on another network or a guest Wi-Fi that isolates clients, a VPN or managed profile (Intune) blocks the local network, or the firewall step is missing. `curl http://<address>:4601/ping` from another computer on the network tells which side fails.

## Fault injection

For device checks that need a server or a network that misbehaves in a repeatable way (offline UX, OUX-0.03). Host-side tools in `faultproxy/`, Python 3.9 standard library and bash 3.2, not part of Gradle. Test AVDs only.

### Safety rules

- Test AVDs only: a `cithara_*` AVD started with `-port 5560` (serial `emulator-5560`). **Never `emulator-5554`** (the developer's own emulator) and never a phone; `emulator-rules.sh` refuses both.
- Always pass the serial: `adb -s emulator-5560 ...`.
- Remove every rule after a check: `faultproxy/emulator-rules.sh emulator-5560 rules-off`, then `status` must print `no rules`. `status` lists only the rules the script adds: after F8 also check that `iptables -S OUTPUT` and `ip6tables -S OUTPUT` show no `REJECT` rule (see F8 below). Stop the proxy (Ctrl-C), turn airplane mode off, restore animation scales.
- Checks that only read may use the developer's Navidrome (`10.0.2.2:4533`). **Never write to it** (likes, ratings, playlists, shares, scrobbles, passwords): writes go to the Docker servers (Navidrome on 4601).
- Scrobbling off unless a check tests scrobbles on a Docker server. On the developer's Navidrome play only tracks shorter than 10 minutes: longer ones create server bookmarks.
- Scrobbling off does not make a check read-only: pending outbox deliveries queued earlier for that server are sent as soon as the app connects, and playback can write positions and play counts. Anything that may write goes to a Docker server or a test account.
- Process death without `force-stop` when background work is under test: `force-stop` also cancels the app's scheduled work and alarms, which hides what the app does after a real process death. `adb shell am kill` does not end a process that runs a foreground (playback) service; use `adb shell run-as <package> kill <pid>` (debug builds), or `am force-stop` when no background work is under test.
- Evidence never contains credentials, tokens, full media URLs or query strings. The proxy's log has none by design.

### Fault methods

`<port>` is the server port as the emulator sees it: 4533 (local Navidrome) or 4601 (Docker Navidrome).

| ID | Fault | How |
|---|---|---|
| F1 | Device network loss | `adb -s emulator-5560 shell cmd connectivity airplane-mode enable`, later `disable` |
| F2 | Server refused, device online | `faultproxy/emulator-rules.sh emulator-5560 reject-on <port>` |
| F3 | Server black-holed (packets dropped) | `faultproxy/emulator-rules.sh emulator-5560 drop-on <port>` |
| F4 | Latency | Proxy rule `delay_ms` |
| F5 | One endpoint stalls | Proxy rules `match` (regex on the endpoint name, e.g. `^getAlbum$`) and `stall` |
| F6 | HTTP status from the server side (5xx, 401, 3xx) | Proxy rules `status`, or `redirect`, with `match` |
| F7 | Subsonic error envelope on HTTP 200 (e.g. error 40) | Proxy rule `subsonic_error` |
| F8 | Wi-Fi without validated internet, server reachable | See "F8: a network without validated internet" below (verified on the test AVD; not managed by `emulator-rules.sh`) |
| F9 | Reverse proxy up, music server down | `./up.sh proxy`, then stop the server's container (`docker stop cithara-test-<server>-1`, e.g. `cithara-test-navidrome-1`; never the developer's own container `navidrome`): the proxy ports 4611 to 4615 (HTTP) and 4621 to 4625 (HTTPS) answer 502 |
| F10 | Process death | `adb -s emulator-5560 shell run-as <applicationId> kill <pid>` (debug build; `am kill` does not end a process with a foreground playback service; `force-stop` only when no background work is under test) |

### The proxy

`faultproxy/faultproxy.py` listens on `127.0.0.1:4599` only, forwards to the upstream, and applies rules. Run it from the repository root:

```sh
python3 tools/api-compat/faultproxy/faultproxy.py --upstream 127.0.0.1:4601 # Docker Navidrome (--upstream is required)
python3 tools/api-compat/faultproxy/faultproxy.py --upstream 127.0.0.1:4601 --rules tools/api-compat/faultproxy/rules.example.json
python3 tools/api-compat/faultproxy/faultproxy.py --self-test               # no emulator, no server needed
```

Options: `--upstream host:port` (required, no default; port 4533, the developer's own server, is refused and the proxy does not start), `--listen-port` (4599), `--control-port` (4598), `--rules <file>`. It exits 1 with a message when a port is taken. It forwards method, headers and body, streams large bodies (audio, `Range` requests work), and logs one line per request on stdout: time, endpoint name, outcome (`200 1234B`, `injected 503`, `STALL`, `+8000ms`). Never query strings, headers or bodies. The log is also the "requests sent" count for a check: count the lines of an endpoint. Plain HTTP only: it does not terminate TLS.

To make the app go through it without changing the server address in Cithara, redirect the emulator's traffic for the server port to the proxy (the host's loopback is `10.0.2.2` for the emulator):

```sh
tools/api-compat/faultproxy/emulator-rules.sh emulator-5560 nat-on 4601    # the Docker server's port
```

The app keeps `http://10.0.2.2:4601`; the proxy's upstream must be the same server (`--upstream 127.0.0.1:4601`). `GET http://127.0.0.1:4598/__fault` answers `{"source": ..., "rules": [...], "upstream": "127.0.0.1:4601"}`: E2E020OfflineScreensTest reads the upstream from it and fails the case, before any traffic goes through, when it is missing or is port 4533.

**Rules.** A list of rules; the first rule whose `match` fits the endpoint name applies (`/rest/getAlbum.view` is `getAlbum`; empty or absent `match` fits everything, so keep a catch-all last). Examples of each field: `faultproxy/rules.example.json`.

| Field | Effect |
|---|---|
| `match` | Regex (`re.search`) on the endpoint name |
| `delay_ms` | Wait, then do what the rest of the rule says, or forward |
| `status` | Answer this HTTP status with a short text body |
| `stall` | Accept the request and never answer; the socket is kept until the client closes it |
| `subsonic_error` | HTTP 200 with a `failed` envelope and this error code (or `{"code": N, "message": "..."}`): JSON when the request's `f` is `json`, XML when `f` is absent or `xml` |
| `redirect` | A 3xx status; `Location` is the same path on the origin the client used (from its `Host` header) |

**Where rules come from.** Rules sent to the control port win while they are set (an empty list also wins); `DELETE` clears them and the `--rules` file (re-read on every request) applies again. The control port is `127.0.0.1:4598`, from the emulator `10.0.2.2:4598`:

```sh
curl -s -X POST 127.0.0.1:4598/__fault -d '[{"match":"^getAlbum$","stall":true}]'   # replace the rules
curl -s 127.0.0.1:4598/__fault                                                       # {"source": ..., "rules": [...]}
curl -s -X DELETE 127.0.0.1:4598/__fault                                             # clear
```

A body is a list of rules, `{"rules": [...]}` or one rule object; a bad rule answers 400 and changes nothing. Typical rules: `[{"delay_ms":8000}]` (F4), `[{"status":503}]` (F6), `[{"match":"^ping$","subsonic_error":40}]` (F7).

### Emulator rules

`faultproxy/emulator-rules.sh <serial> nat-on <port> | reject-on <port> | drop-on <port> | rules-off | status`. It needs an explicit emulator serial, refuses `emulator-5554`, runs `adb root` and waits for the device before it touches `iptables`.

| Command | iptables rule added on the device |
|---|---|
| `nat-on <port>` | `-t nat -I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j DNAT --to-destination 10.0.2.2:4599` |
| `reject-on <port>` | `-I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j REJECT --reject-with tcp-reset` |
| `drop-on <port>` | `-I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j DROP` |
| `rules-off` | Deletes every rule of the three kinds above (filter and nat `OUTPUT` to `10.0.2.2`) until none is left; nothing else |
| `status` | Lists them, or prints `no rules` |

`nat-on` only redirects new connections: connections the app opened before it (OkHttp keeps them alive for minutes) still go straight to the server, so API requests can bypass the proxy while covers go through it. After `nat-on`, restart the app (send it to the background with `adb -s emulator-5560 shell input keyevent 3`, then end the process with `adb -s emulator-5560 shell run-as <applicationId> kill <pid>` (debug builds; `adb shell am kill` does not end a process that runs a foreground playback service) or `adb -s emulator-5560 shell am force-stop <applicationId>` (when no background work is under test), and launch it again) or toggle airplane mode, and check the proxy log for the endpoint you expect.

After `nat-on`, the filter table sees the destination port that the NAT rule produced: **4599**. So with the proxy in the path, `reject-on 4599` or `drop-on 4599` act on the proxied traffic, and `reject-on <port>` no longer matches. Without `nat-on`, use the server port. Rules do not survive a cold boot of the emulator, but do survive a snapshot restore: always run `rules-off`.

### F8: a network without validated internet

Goal: the device's default network is connected and the server is reachable, but Android's connectivity check fails, so the network never gets the `VALIDATED` capability (as on a Wi-Fi with a LAN-only server and no internet). Verified on `cithara_e2e2` (API 37) on 2026-12-02. On these AVDs the default network is the emulated **mobile** network, not Wi-Fi; the procedure works on whichever network is the default. `emulator-rules.sh` does not manage these rules.

1. `adb -s emulator-5560 root`.
2. Block everything except the emulator's own network (host `10.0.2.2`, DNS `10.0.2.3`) and loopback, for IPv4 **and** IPv6 (the connectivity check also uses IPv6; with the IPv4 rule alone the network still validates):
   - `adb -s emulator-5560 shell 'iptables -I OUTPUT ! -o lo ! -d 10.0.2.0/24 -j REJECT'`
   - `adb -s emulator-5560 shell 'ip6tables -I OUTPUT ! -o lo -j REJECT'`
3. Make Android create and evaluate a new network: `adb -s emulator-5560 shell cmd connectivity airplane-mode enable`, wait 4 s, then `… airplane-mode disable`; wait about 40 s. (`svc wifi` / `svc data` toggles did not trigger a new evaluation.)
4. Verify: `adb -s emulator-5560 shell dumpsys connectivity | grep -E '^  NetworkAgentInfo'`. The default network's score policies list `EVER_EVALUATED` but neither `EVER_VALIDATED` nor `IS_VALIDATED`. The server still answers: `adb -s emulator-5560 shell 'toybox nc -z -w 3 10.0.2.2 <port> && echo open'`.
5. Undo: `adb -s emulator-5560 shell 'iptables -D OUTPUT ! -o lo ! -d 10.0.2.0/24 -j REJECT'` and `adb -s emulator-5560 shell 'ip6tables -D OUTPUT ! -o lo -j REJECT'`, then the airplane-mode cycle of step 3; after about 25 s the new network shows `IS_VALIDATED` again. Check with `iptables -S OUTPUT` and `ip6tables -S OUTPUT` that no `REJECT` rule is left.

### End-to-end suites that need the fault proxy

The offline screens suite (`E2E020OfflineScreensTest`, OUX-4.01) drives the proxy from the device. Run it on a test AVD (`emulator-5560`, never `emulator-5554`; an image that allows `su`) against Docker Navidrome and gonic:

```sh
tools/api-compat/run-e2e.sh navidrome emulator-5560 --fault-proxy --class com.gesaracino.cithara.e2e.E2E020OfflineScreensTest
tools/api-compat/run-e2e.sh gonic emulator-5560 --fault-proxy --class com.gesaracino.cithara.e2e.E2E020OfflineScreensTest
```

What `--fault-proxy` does: starts `faultproxy.py --upstream 127.0.0.1:<the server's port>` in the background (the port is read from `CLIENT_BASE_URL`; the script refuses 4533 and a proxy that is already running, and never passes a secret to it), waits until `127.0.0.1:4598` answers, and stops it when the run ends, also after a failure or an interrupt (an `EXIT` trap). When the run ends (also after a failure or an interrupt) it runs `emulator-rules.sh <serial> rules-off` and switches airplane mode off, for every run on an `emulator-NNNN` serial. The proxy's log, endpoint names and outcomes only, is saved as `faultproxy.log` in the results folder.

How the tests use it: a case sends its rules to the control port as `10.0.2.2:4598` (the client refuses any other address), puts in the NAT rule of `emulator-rules.sh nat-on <server port>` itself through `su 0 iptables` (the app keeps its configured address; the app's client is built again so that its connections are new), and removes the rules, the NAT rule, the outage rule of E2E015 and airplane mode in `@After` and in a `finally`. A case that needs the proxy and finds none on the control port skips with the ledger reason `needs configuration`; so does a case on a device without `su`. Cases that a server cannot serve skip with their own reason: the Podcast tab on Navidrome (`getPodcasts` unsupported) and Share on gonic (`createShare` unsupported).

| Class | What it covers |
|---|---|
| `E2E020OfflineScreensTest` | Saved, never-opened and known-empty sections offline; folder browsing and the Podcast tab offline; offline search over downloads; "Loading…" under latency; one stalled endpoint; a 502 (server problem chip); refused credentials (sign-in needed, then resumed; the stand-in for a password change, no password is changed anywhere); one message per server-dependent action offline (instant mix, share, create playlist, unlike, pull); the chip clearing by itself within 15 s of the network's return; the start-up check with an unroutable local address (CON-14). Other end-to-end classes (`E2E010Test` to `E2E018Test`, `ArtistSimilarArtistsTest`, `RatingConflictE2eTest`) are described in their own KDoc and need no proxy |

`E2E022HeldDeliveryTest` checks that saving does not wait while a request hangs:

```sh
tools/api-compat/run-e2e.sh navidrome emulator-5560 --fault-proxy --role ADMIN --class com.gesaracino.cithara.e2e.E2E022HeldDeliveryTest
```

The heart case works with the default role. The radio case needs the administrator role on Navidrome, Gonic and Ampache, and a server with radio writes (not LMS). It is run by hand: no workflow runs it.

### Offline playback, delivery and flapping (`E2E021OfflinePlaybackSyncTest`) and the host harness

```sh
tools/api-compat/run-e2e.sh navidrome emulator-5560 --class com.gesaracino.cithara.e2e.E2E021OfflinePlaybackSyncTest
tools/api-compat/run-e2e.sh gonic emulator-5560 --class com.gesaracino.cithara.e2e.E2E021OfflinePlaybackSyncTest
```

It needs no proxy; it uses airplane mode (no network) and the server's port refused with `su 0 iptables` (an emulator image that allows `su`; otherwise the cases skip with `needs configuration`). Cases: a mixed queue offline (the song that is not on the phone is skipped within 2 s, with its notice), a queue of remote songs (paused with the reason, no connection tried), a song downloaded after it was queued, a rating + playlist edit + play queue delivered after the network returns with no restart, an artist page with a pending like and rating after the app starts again with its memory gone (a stand-in for process death: the test runs in the app's own process, so a kill from the test would end the run; the real kill is the manual check in the class's KDoc), ten server toggles 2 s apart (chip changes, connections bounded), and the PLB-12, PLB-11 and CON-20 checks (each a case that asserts the expected behaviour: a failure confirms the finding).

**Host harness.** Four cases need something done on the host while the emulator is offline: `RatingConflictE2eTest` and three opt-in cases of `E2E014Test` (`offlineRemovalPreservesConcurrentServerAppend`, `useServerVersionRestoresOpenPlaylistAfterOfflineRemovals`, `applyMyEditResolvesAllOfflinePlaylistRemovals`). `--host-harness` starts `e2e-host-harness.sh <server> <serial>` for the run and passes their opt-in arguments (`e2eRatingHost`, `e2ePlaylistHostAppend`, `e2ePlaylistHostReplace`, `e2eCaptureConflict`):

```sh
tools/api-compat/run-e2e.sh navidrome emulator-5560 --host-harness --class com.gesaracino.cithara.e2e.RatingConflictE2eTest
tools/api-compat/run-e2e.sh navidrome emulator-5560 --host-harness --class com.gesaracino.cithara.e2e.E2E014Test#offlineRemovalPreservesConcurrentServerAppend
```

The harness reads the `E2e` log tag of the emulator (cleared once at its start) and, per marker, uses the run's USER account on the Docker server: `rating-host-four <song>` sets four stars and reads them back, `rating-host-check-three <song>` confirms three, `playlist-host-append <list> <song>` appends a song, `playlist-host-replace <list> A B C D` replaces the playlist with `D C B A D C B`, `playlist-conflict-ready` takes a screenshot into the results folder; each ends by setting `cithara_e2e_rating_host`, `_playlist_append`, `_playlist_replace` or `_conflict_capture` to `done` (or `confirmed`), and leaves it unset, saying why, when its check fails. It refuses `emulator-5554`, a physical device, a server that is not on this machine's loopback and port 4533; `run-e2e.sh` stops it in its exit trap and saves its scrubbed log as `host-harness.log`.

**Process termination during a held delivery (`e2e-process-kill.sh`).** An instrumented test runs in the app's process and cannot kill itself and continue, so `E2E023ProcessKillTest` has three phases that `e2e-process-kill.sh <server> <serial> [--role ROLE] [--no-install]` drives with `am instrument` (the app's data kept between them; `connectedFullDebugAndroidTest` uninstalls the app, so it is not used): step 1 stalls `setRating`, `star` and `unstar` on the fault proxy (which the script starts itself), rates a song and likes another and waits; the script terminates the process with `adb shell run-as com.gesaracino.cithara.debug kill <pid>` (not force-stop); step 2 restarts, asserts both changes are in Room with the stall still in place, lifts the stall and asserts the server holds them and no row is left; the script then counts in the proxy log that exactly one `star` and one `setRating` reached the server (a stalled request is logged `STALL` and never forwarded). The server must be up and READY; the emulator must allow `su`; the app's data on it is cleared first. The cleanup phase runs on any exit. The class's tests skip as `not applicable` unless the script passes `e2eProcessKill`. It is run by hand: no workflow runs it.

```sh
tools/api-compat/e2e-process-kill.sh navidrome emulator-5560
```

**Process termination between the two steps of saving a resume position (`--scenario resume`).** `E2E024ResumeProcessEndTest` holds a write transaction on the app's database while the production save runs, so that the preferences are written and the outbox entry is not; the script reads both from outside, terminates the process, starts the app normally with its launcher activity, and checks the one entry, the server's bookmark and one `createBookmark` in the proxy log. A last run recreates only the playback service, as the contrast. It needs a second account (`--other-role`, default `ADMIN`) and `sqlite3` on the emulator, and its tests skip without the opt-in argument `e2eResumeKill`. It is run by hand: no workflow runs it.

```sh
tools/api-compat/e2e-process-kill.sh gonic emulator-5560 --scenario resume
```

## The offline subset (CI)

The annotation `com.gesaracino.cithara.e2e.support.OfflineSuite` (OUX-4.04) tags the end-to-end cases that cover the server away, the network gone or the connection cut, and what is sent afterwards. Tagged:

- `E2E015Test`: `theOfflineBadgeAndSheetFollowTheServer`, `theOfflineSheetNamesTheNetworkWhenThePhoneIsDisconnected`, `cachedScreensCanBeBrowsedWhileTheServerIsAway`, `aDownloadedSongPlaysWhileTheServerIsAway`, `aLikeMadeOfflineReachesTheServerWithoutRestart`, `aLikeMadeOfflineReachesTheServerAfterReconnect`, `aPlayMadeOfflineReachesTheServerWithItsTime`, `aDownloadAskedForWhileTheServerIsAwayCompletesWhenItIsBack`, `songsAreDownloadedToAFolderTheUserChoseAndPlayOffline`
- `E2E011Test#lib23_browsingScreensKeepWhatWasLoadedWhenTheServerIsUnreachable`
- `E2E013Test`: `seeksATranscodeTheCacheHoldsWholeWithNoNetwork`, `reconnectsAStreamAfterAShortInterruption`, `offersRetryAfterALongerInterruption`
- `E2E014Test`: `aLikeMadeOfflineIsSentWhenTheNetworkIsBack`, `aRatedAlbumKeepsItsStarsWhenThePhoneIsOffline`, `aSongRatingStaysInThePlayerAfterSkippingBackOffline` (the three opt-in host-assisted playlist cases also use airplane mode but need `--host-harness`, so they are not in the subset)
- the whole classes `E2E018Test`, `E2E020OfflineScreensTest` and `E2E021OfflinePlaybackSyncTest`

Run it on a test emulator against Docker Navidrome:

```sh
tools/api-compat/run-e2e.sh navidrome emulator-5560 --annotation com.gesaracino.cithara.e2e.support.OfflineSuite --fault-proxy
```

`--annotation` is combined with the package filter (default `com.gesaracino.cithara.e2e`); it excludes `--class`. A new offline case gets `@OfflineSuite` and a line above.

The weekly workflow `.github/workflows/offline-suite.yml` (Tuesday 03:47 UTC and manual dispatch, `ubuntu-latest`, 120 minutes) does exactly that on a CI emulator, with no third-party action to start the emulator (the project's rule; the workflow uses the same SHA-pinned `gradle/actions/setup-gradle` as the repository's other workflows) and no repository secrets: it opens `/dev/kvm` with the udev rule GitHub documents, generates the dataset like `server-integration.yml`, builds the app and test APKs (`assembleFullDebug assembleFullDebugAndroidTest`, so the compile does not compete with the emulator's first minutes and `run-e2e.sh`'s Gradle call only installs them), starts the emulator with `ci-emulator.sh start`, runs `run-e2e.sh navidrome <serial> --annotation … --fault-proxy --strict-skips` (a case skipped as "needs configuration", for example because `adb root` or the proxy failed, fails the job instead of passing as a skip; fresh mode: the script starts and stops the server; the log masking of the integration workflow wraps it), uploads `tools/api-compat/results/` as `offline-suite-results` (never `.secrets/` or `.data/`) and stops the emulator. There is no retry, per case or per job.

`ci-emulator.sh start` installs `system-images;android-<API>;google_apis;x86_64` (default API 35, `CI_EMULATOR_API`), creates the AVD `cithara_ci` (`CI_EMULATOR_AVD`; an AVD of that name is replaced) in one explicit folder, exported as `ANDROID_AVD_HOME` before `avdmanager` and the emulator run (the caller's `ANDROID_AVD_HOME` if set, else `${ANDROID_USER_HOME:-$HOME/.android}/avd`; without it `avdmanager` writes under `$XDG_CONFIG_HOME/.android/avd` when that folder exists, as on a hosted runner), starts it with `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -port 5560` (`CI_EMULATOR_PORT`; 5554 is refused), waits for `sys.boot_completed` (`CI_EMULATOR_BOOT_TIMEOUT`, 600 s), then sets `svc power stayon true`, a very long screen-off timeout, the three animation scales to 0 (no MENU key press: it opens the launcher's options popup), and `adb root`, then runs the readiness check, and prints the serial (also to `$GITHUB_OUTPUT`). The check polls every 2 s for at most `CI_EMULATOR_READY_TIMEOUT` (300 s) until the boot animation is stopped, the keyguard is not showing, the focused window is the home app's and `cmd activity wait-for-broadcast-idle` has returned (then the focus is checked once more). A focused `Application Not Responding` or `Application Error` window is a blocking dialog: only an ANR of exactly the home app (never a package starting with `com.gesaracino.cithara`) is handled, at most once per check (evidence, `am force-stop` of the home app, `am start -W` of the home intent); any other one (another process, a crash, Cithara, a second launcher ANR) is never dismissed and fails the check with its kind, process and evidence, as does the deadline. No global setting is changed. Evidence goes to `CI_EMULATOR_EVIDENCE_DIR` (default `tools/api-compat/results/ci-emulator/`, uploaded with the results): `readiness.txt`, and after a launcher ANR, a blocking dialog or a timeout a screenshot and the sanitized events (time, kind, pid, process, the ANR reason or the exception class only). `ci-emulator.sh stop` saves the run's sanitized events as `events-at-stop.txt` and kills the emulator. By hand on Linux it needs `ANDROID_HOME` with the command-line tools and a usable `/dev/kvm`. On macOS it refuses (the Mac has its own AVDs) unless you pass `--allow-macos` or set `CI_EMULATOR_ALLOW_MACOS=1`, usually with `CI_EMULATOR_ABI=arm64-v8a`.

## Android Auto offline protocol (desktop head unit)

For OUX-3.05's behaviour (saved library, fast failures, reasons, download marks). It needs a phone with Android Auto and the desktop head unit (DHU); the emulators here do not run Android Auto. **Consent rule: never accept the Android Auto consent or permission screens on the user's own phone on their behalf; the user does it, or the check waits.**

1. Phone: Android Auto in developer mode (tap its version ten times, then "Start head unit server" from the menu). Computer: Android SDK `extras/google/auto/desktop-head-unit` installed.
2. `adb -s <phone serial> forward tcp:5277 tcp:5277`, then `desktop-head-unit` (from the SDK's `extras/google/auto`). Connect Cithara's `full` or `play` build with a server that holds a saved library (open Home, Albums, Artists, Playlists, Genres and Radio on the phone once while online), at least one downloaded album and, on a server with podcasts, one downloaded episode. Open a few folder levels in the car while online. A test server on this computer is reachable from the phone over USB with `adb -s <phone serial> reverse tcp:<port> tcp:<port>` and the address `http://127.0.0.1:<port>`, with no LAN exposure. The tunnel carries the media stream over USB even in airplane mode: remove it (`adb -s <phone serial> reverse --remove tcp:<port>`) before playing a song that is not downloaded, and to have the server away while the phone keeps its network.
3. Online: browse Albums, Artists, Playlists, Downloads in the car UI; play a song. They load as before.
4. Airplane mode on the phone (`adb -s <phone serial> shell cmd connectivity airplane-mode enable`). Observe, each in the DHU:
   - Albums, Artists, Playlists, the starred lists, Recently played, Most played, Recently added, Genres and Radio show the **saved library** (what the phone saved; a genre lists its downloaded songs; Radio includes the stations added on the phone; Podcast lists the downloaded episodes, newest first), with no long wait; Downloads still lists the downloaded songs; a list with nothing saved shows one message row that opens Downloads.
   - Folders show the levels opened before, from the HTTP cache; a level never opened shows the message row ("No connection", or "<server> isn't answering" with only the server away).
   - **Fast failures:** each tap answers at once (under 2 s), also with only the server away (`su 0 iptables -I OUTPUT -p tcp -d <host> --dport <port> -j REJECT --reject-with tcp-reset` on an emulator-hosted server; on a phone, stop the server).
   - Downloaded songs and albums carry the **download mark** (OUX-3.05), folder songs included; others do not.
   - Play a song that is not downloaded (for example from Recently played): the car shows the **reason** ("You're offline. Couldn't play this song.", the sentence of the phone's message bar) and playback stops; the next song does not start by itself (`OFFLINE_FIRST.md` §8.1).
   - Search or say "play <title of a downloaded song>": the downloaded match plays.
   - Tap Quick Mix, or the instant mix of an artist page opened before going offline (an artist page opened offline has no instant-mix row): no request is sent, what was playing goes on, and the car shows "No connection", or the title the phone's offline sheet gives the server (for example "<server> isn't answering").
5. Airplane mode off: the lists load again by themselves.
6. Record in the execution log: date, phone and DHU versions, what each step showed, "not validated on a car host" when no phone was available.

## Logs and results

`collect.sh <target|all> [folder]` writes, per target, to `results/<date>/<target>/` (git-ignored; with `all` and a folder, one sub-folder per target): `<service>.log` of every service (running or stopped), `containers.txt` (state, exit code, image reference with digest, image id), `dataset.txt` (dataset version and manifest hash), Ampache's own log files, and `notes.txt`. A target with no container gets the facts only. Runners can call it on exit. `run-integration.sh` calls it twice per server: for the server into `results/<date>/<server>/`, and for `aux` into `results/<date>/<server>/aux/` (`feed.log`, `feed-prep.log`, `radio.log`, `radio-source.log`, and its own `containers.txt`, `dataset.txt`, `notes.txt`), so that a podcast case that fails because of the feed can be read.

Credentials in logs are real. What each server leaks, and how `collect.sh` deals with it:

| Leak | Where | Handling |
|---|---|---|
| LMS logs every failed Subsonic call with its parameters, token and salt (`with params = {s=...}, {t=...}`; FU-31) | LMS container log | the line is replaced by a marker (its time stamp stays) |
| Ampache's image prints its internal MariaDB password once at the first start (`mysql -uadmin -p...`; FU-36) | Ampache container log | the value is masked, and also searched for in the result |
| Nextcloud Music logs request URLs with `p` (the API password) when it warns "Request ... is not supported" (FU-37) | `nextcloud.log` | that log is switched off by `init.sh` (`logfile` is `/dev/null`), so nothing is collected from it; the Apache access log is written without query strings. A real server with the log on keeps users' passwords there: mentioned for REL-003 |
| Request URLs with `u`, `p`, `t`, `s`, `apiKey` | any log | the query string after `?` is removed; any remaining parameter of those names has its value masked |
| `Authorization` headers, Bearer tokens, JWTs | any log | masked |
| The values in `.secrets/*.env` and `.data/*/secrets/*`, also URL-encoded | any file | replaced by `[masked secret]` (compared as text, never printed) |

After filtering, `collect.sh` searches the whole target folder again for those values and for unmasked query parameters. A match prints the file name (never the value), removes the file when `collect.sh` wrote it, and exits 1. Do not save container output any other way (`docker logs > file`, `logs.sh > file`). On Linux the containers create the files under `.data/` as root (the Nextcloud secrets with mode 600), which `collect.sh` then cannot read; with `COLLECT_USE_SUDO=1` (set by the CI workflow) it reads them with `sudo -n`, and never calls `sudo` otherwise.

**Instrumented tests on a device or emulator.** The Android Gradle plugin saves a raw logcat per test under `app/build/outputs/androidTest-results/connected/.../logcat-<class>-<test>.txt`. With a debug build these files hold request lines with `u`, `t`, `s` (and `p` in Legacy sign-in mode). Delete them after every run (the runners of E2E-002 to E2E-004 must do it); do not commit, attach or paste them. The test credentials are also visible in the Gradle and `am instrument` command lines, in the process list only.

## Real-server tests of queued writes

A change made on the phone is first saved in the outbox, then sent later. A test that only checks that the server accepts a raw request would miss the part the app owns, so the radio cases of `INTEG026Suite`, `INTEG027Suite` and `INTEG028Suite` follow each write through the production outbox. The harness is `RadioOutboxHarness` (`app/src/test/java/com/gesaracino/cithara/servertest/support/`): production classes over a test database, aimed at the live server's route.

| Stage | The case checks |
|---|---|
| SAVED | the row is in the outbox, fresh and pending, and no write request reached the route (its requests are taken in before they are counted) |
| DISPATCHED | the processor sent the write request |
| ANSWERED | the server's answer was taken in |
| SERVER_STATE | an independent read shows what the server holds |
| RECONCILED | the app's saved list matches the server |
| TERMINAL | the row is delivered, or refused with its reason |

- **Delivery is driven by the case.** The harness records that delivery was requested and does nothing more; the case runs the app's in-process trigger (`deliver()`) when it wants the processor to run, so it can look at the state between the save and the send. The offline supplier of the trigger is the case's offline gate.
- **A case never passes on `PENDING`.** A row still waiting is not a delivery: the case waits for a terminal state or fails. Every assertion of a case that writes through the harness runs inside a stage scope (`atStage` when the check completes the stage, `checkAt` when it only verifies something), so the failure names the stage not reached, the last stage completed, the row's state and attempts and the number of write requests; never a URL, a credential or the server's message. The raw-client cases (the Ampache open finding, the read of the list) have no outbox stage.
- **Fault hooks** (`LiveRoute`, the route between the test and the server): `refuseConnections()` and `acceptConnections()` make the server unreachable; the gateway fault forwards the request to the server, then answers `504`, which loses the answer of a write that did reach the server; `holdAnswers()` forwards the request, then keeps its answer from the client until `releaseAnswers()` (or a time limit), so a case can act while a delivery pass is still running.
- **Radio roles.** The OpenSubsonic documentation says the three radio writes are for administrators. Navidrome, Gonic and Ampache refuse an ordinary user (error 50); Nextcloud Music lets every user write its own stations; LMS has no radio. The allowed roles are `radioWriters` of each server in `app/src/sharedTest/java/com/gesaracino/cithara/servers/ServerExpectations.kt`; a run that contradicts them is a failing case, and the set is corrected only with evidence. The end-to-end radio cases are role-aware: `run-e2e.sh --role USER` runs the permission scenario, `--role ADMIN` the success scenarios (the role reaches the device as `e2eRole`).
- **INTEG-027** covers: an account without radio rights (refused, nothing sent again), an unreachable server (retried, delivered once), the offline gate, a lost answer (uncertain, reconciled, no second create), a restart (new objects deliver the saved row), ordering of updates, deletes and creates of the same station, isolation between servers and accounts (and the purge of a server), a wrong secret (authentication ends the attempt; delivery follows the sign-in), and concurrent delivery (two passes started together, or a second pass while the first waits for its answer, send one create; a change saved while a pass runs is delivered once).
- **INTEG-028** covers an unclear answer to the radio list, on the five servers: the route answers the list request itself (`LiveRoute.answerWith(operations, status, contentType, body, times)`, which does not forward it: a stand-in for a proxy, a gateway or a failing server) with Ampache's error 0 body, a 404 page, a 410 or 501 without a Subsonic body, or a 502 or 503. The cases show that the production outbox keeps the create waiting (`retry`) with nothing sent and nothing recorded about the operation, reads the list again once the fault is gone and delivers the station once where the server has a working list (on LMS, which has none, the row stays waiting and no create is sent), and queues a second station saved after such an answer instead of refusing it.

The other in-repository compatibility expectations are the same `ServerExpectations.kt` (counts, extensions, unsupported operations, per server) and `versions.md` (the pinned images, regenerated by `./collect.sh --versions`).

### Results comparable with CI need fresh data

The CI jobs start every server from empty data. A local run is equivalent only after `./reset.sh <server> --yes` and the quick-start steps; on data that earlier runs have used, two cases differ:

- an Ampache scrobble case depends on the plays already recorded for the account;
- the podcast byte-range case of INTEG-023 runs only when an earlier run left a downloaded episode (on fresh data it is skipped).

The expected-results guard below compares with the lists recorded from a fresh run, so a run on used data may report them as a changed skip.

## Expected results of the integration runs (the guard)

A skipped case does not fail Gradle, and the integration suites have many legitimate skips (`unsupported`, `not applicable`, `capability not declared`, `needs configuration` such as a case that runs only in an exclusive run, and `open finding`). So that a case that is skipped by mistake, or that silently disappears, cannot leave a run green, every server has a reviewed list of the outcome of each case: `expected-results/<label>.tsv`. `<label>` is the name of the results folder (`navidrome`, `gonic`, `lms`, `ampache`, `nextcloud`; the variants `ampache-transcode` and `nextcloud-ffmpeg` have their own list; with `AMPACHE_TRANSCODE=1` the runner looks for `ampache-transcode`, although the results folder is still `ampache`).

The list has one row per case, with the header `test`, `exclusive`, `shared` (tab-separated):

- `test`: the case as `skip-ledger.tsv` names it, `<package below servertest>.<Class>.<method>`, e.g. `common.INTEG026Suite.aStationIsAddedListedEditedAndDeleted`.
- `exclusive`, `shared`: the expected outcome in an exclusive run (`CITHARA_IT_EXCLUSIVE=true`) and in a shared one: `pass`; `skip:<category>` (the ledger's category: `unsupported`, `capability not declared`, `needs configuration`, `not applicable`, `open finding`); `open:<F-xx>:<signature>` (an `@OpenFinding` case that fails as expected); `-` (that mode has not been recorded yet: a case that is not in the run is ignored, and a case that is in the run is judged like an unlisted one, so a pass is a `NOTE` and a skip, an open-finding failure or a failure fails).

**The check.** After the Gradle run, `run-integration.sh` runs `python3 expected_results.py check <results folder> <label> <mode>` (mode `exclusive` when `CITHARA_IT_EXCLUSIVE` is `true`, else `shared`). It prints one line per problem, with the case and the categories only (never the reason of a skip), and exits 1 on a problem. The run then fails with its own reason, `expected-results check failed: ...`, which is not a test failure and not an infrastructure failure; the summary block shows the check's result and its first problems. Problems (`FAIL`): a skip the list does not name or expects as a pass (`unexpected skip`), a changed category (`skip category changed`), an open finding that fails differently (`open finding fails differently`), a listed case that is missing from the results (`missing case`), an unlisted case that was skipped or is an open finding, a failed case, a list that records nothing for the mode. Notes (`NOTE`, the run stays green, update the list): a listed skip that now runs, an open finding that no longer fails or was fixed (`finding fixed: remove the annotation`), an unlisted case that passed. Without a list for a plain server label the run fails (`no expected-results list for <label>`); for another label without a list it prints `not checked` and does not fail (both variants have a list since 2026-12-18, so their runs are checked like the plain servers). There is no option that turns the check off.

**The open-finding signature.** For an `@OpenFinding` case that fails, `SkipLedger` writes the reason `expected failure (F-xx): <ExceptionSimpleName>: <first line of the message>`: known secrets are replaced, anything that looks like a URL or a query string is replaced by `<url>` or `<query>`, and the text is cut at 160 characters. The list pins it: the check passes when the finding is the same and the recorded signature is a prefix of the one seen, so a case that fails for another reason (for example it never reaches the server) fails the run. A signature that holds a volatile value (a count, an id) can be shortened by hand to the stable start (`write` keeps such a trimmed cell while it still matches the run, and prints one `REPLACED` line, case and finding only, for an open-finding cell it has to replace); an empty signature (`open:F-06:`) accepts any failure of that finding.

**Writing and updating the list.** From a reviewed run (read the skips, the open findings and the notes first; a mistake here makes the guard approve it):

```
python3 expected_results.py write results/<date>/<label> <label> exclusive
python3 expected_results.py write results/<date>/<label> <label> shared
git diff expected-results/<label>.tsv     # review like code, then commit
```

`write` creates the list or updates the column of that mode (the other mode's column is kept), sorted by case name; a case that is not in the run gets `-` in that mode (and is dropped when both are `-`); a failed case is not recorded (a warning names it). Run it again after a suite change or when the check prints a `NOTE`. `python3 test_expected_results.py` is the self-test of the check (synthetic data, no server; it also runs in the workflow before the suite). Python 3, standard library only.

## Updating a server version

A version update is a change to one `versions.env`, reviewed like code.

1. Find the new tag and the digest of its multi-arch index (for example `docker buildx imagetools inspect <image>:<tag>`; this asks the registry).
2. Edit `servers/<server>/versions.env`: tag and digest together (Nextcloud: its image, the database image, and the Music version, URL and SHA-256 together). LMS: the schema guard in `init.sh` aborts when `db_version` is not the known one; re-read the two tables it fills first. Ampache: re-check the installer variables and `bin/cli` commands.
3. Regenerate the list and check it: `./collect.sh --versions > versions.md`, then `git diff versions.md`.
4. `./reset.sh <server> --yes`, `./up.sh <server>`, `servers/<server>/init.sh`, `./wait-ready.sh <server>`. A count that now differs makes `wait-ready.sh` time out and print the numbers: decide with `dataset/README.md` whether the server changed or the expectation was wrong, and edit `dataset/expected.yaml` only with evidence.
5. Re-record the fixtures with the integration runner (`run-integration.sh <server> --record`, task INTEG-003): it writes a new `app/src/test/resources/subsonic/<server>-<version>/` folder and leaves the old one. Compare the two with `diff -r`: a changed answer is either harmless (ids, dates) or a behaviour change, to go into the feature matrix and, if it touches Cithara, a backlog task.
6. Run the JVM tests and the end-to-end suites for that server; remove the old fixture folder when the new one passes.

## Start over

| Goal | Command |
|---|---|
| Wipe one server's data and accounts | `./reset.sh <server> --yes`, then the quick-start steps |
| Stop everything, keep data | `./down.sh all` |
| Back to nothing | `./down.sh all`, then delete `.data/` and `.secrets/` (and `dataset/out/` to regenerate the library; `results/` holds old runs) |

`reset.sh` deletes only `<DATA_ROOT>/<target>`; `DATA_ROOT` in `.env` must not be empty, `/` or contain `..`.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `docker ps --filter name=cithara-test` lists containers you did not start | The project name is shared: another checkout's stack is running. Wait for it or stop it from its own folder; never run two stacks |
| `error: '<server>' is not defined yet` | That server's folder has no `compose.yaml` in this checkout |
| `Cannot connect to the Docker daemon` | Start Docker Desktop (or the daemon) |
| Port already allocated | Another process uses 46xx: change the port in `.env`. Never use 4533 |
| `wait-ready.sh`: "the test account does not sign in" (error 40) | The accounts do not exist (Navidrome after `down.sh`) or `.secrets` is stale: run `servers/<server>/init.sh`. Do not retry in a loop: failed sign-ins are throttled (Navidrome locks after 5, LMS blocks for seconds) |
| `init.sh` stops: "the server has users but the secrets do not match" | Data kept but secrets lost (or the reverse): `./reset.sh <server> --yes` and start again |
| Nextcloud `wait.sh`: "no .secrets/nextcloud.env" | Before the first `init.sh` use `servers/nextcloud/wait.sh --liveness`; `init.sh` also waits by itself |
| `wait-ready.sh` times out with counts that stay put | The scan has not seen every file or the expectation differs: `./logs.sh <server> --tail 100`, then `dataset/expected.yaml` |
| Gonic exits at its first start with `fatal error: fault` (SIGBUS, exit status 2) | Observed once on a Docker Desktop bind mount (its SQLite database; Navidrome had the same problem and moved to a tmpfs). `./reset.sh gonic --yes` and start again fixed it. If it repeats, report it: Gonic's database may need the same tmpfs |
| `reset.sh`: "could not delete ..." | Files owned by a container user (Linux): `sudo rm -rf .data/<server>`, or, for LMS on Linux, create `.data/lms` yourself and set `LMS_RUN_AS=<uid>:<gid>` in `.env` (see `servers/lms/compose.yaml`) |
| `up.sh` of the Nextcloud variant is slow at first | It builds a local image (Debian package download); later starts reuse it |
| HTTP 414 through the proxy on 4611 to 4615 | Intended: nginx's default 8 KB request-line limit (F-07). Use the direct port or a POST |
| 502 through the proxy | That server is down; start it, the proxy finds it within about 5 s |
| HTTPS from a device fails | The test CA is not installed, or `ADVERTISED_HOST` changed: reissue with `down.sh proxy`, `up.sh proxy` ([proxy/README.md](proxy/README.md)) |
| Phone or emulator cannot reach a server | Emulator: `10.0.2.2`, not `localhost`, and the server is up. Phone: see "A phone on the same network" |
| `collect.sh` exits 1 with "LEAK: ..." | A secret survived in a file named in the message (a foreign file in the folder, or an unforeseen log format). `collect.sh` removed its own file; delete the other, fix the filter, never keep the file |

Fixture, dataset and server-specific facts (counts that differ per server, m3u8 import limits, scan timing) are in `dataset/README.md` and `dataset/expected.yaml`.

## Checked

Every command of "Quick start", the variants, `collect.sh` and `versions.md` was run on macOS (arm64, Docker 29.9, Compose 5.6) on 2026-11-25 with the pinned images: all five servers started, initialised, reached the counts of `wait-ready.sh`, and answered from inside the `cithara_mig37` emulator at `10.0.2.2`. The phone section and the HTTPS install on a device are documented from the proxy task, not run here.
