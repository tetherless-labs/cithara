# Test dataset (version 1)

The shared music library for the API compatibility environment: the same content on
Navidrome, Gonic, LMS, Ampache and Nextcloud Music. This folder holds the
**specification** and the **expectations**; the audio files are generated from the
specification by `generate.sh` (DOCKER-003, see "Generating" below) into `dataset/out/`,
which is git-ignored.

Everything is invented: names, titles and lyrics are made up, audio is a generated sine
tone, artwork is a generated image. Nothing is copyrighted.

| File | Content |
|---|---|
| `spec.yaml` | What the library contains: formats, artwork, lyrics, artists, albums, tracks, the generated folder of 600 tracks, playlists, and a `cases` map from each required case to the ids that cover it |
| `expected.yaml` | What may be relied on: nominal counts (`counts`), statements true on all five servers (`independent`), count adjustments per server (`count_adjustments`) and documented per-server differences (`per_server`) |
| `check-spec.rb` | Schema and consistency check (Ruby standard library only) |

## Check it

```sh
ruby tools/api-compat/dataset/check-spec.rb                 # both files in this folder
ruby tools/api-compat/dataset/check-spec.rb spec.yaml expected.yaml   # other paths
```

Exit 0 when everything holds, 1 with one `ERROR:` line per problem, 2 when a file cannot
be read or parsed. It checks that the dataset version is present; every track has the
required fields; ids are unique and references resolve; every album's tracks agree on the
album-level fields (album artists, compilation flag, directory, discs); the 600-track folder
is well formed; playlists refer to existing tracks; every case of the test plan's dataset
table is present (`REQUIRED_CASES` in the script, with the plan's wording, so a reviewer
can compare); and that `expected.yaml` agrees with `spec.yaml` (album, artist, track and
playlist counts, per-format and per-album numbers) and cites the evidence properly.

## What is in the library

63 specified tracks plus one generated folder of 600 one-second tracks (663 tracks),
17 albums, 15 artists (12 album artists, 3 track-only artists), 6 playlists, 12 genres,
years 1965 to 2025 (every decade from the 1960s to the 2020s). The design note's
"about 60 tracks, 8 artists, 12 albums" is met by the track count; the artist and album
counts are higher because each special case needs an artist or album of its own.

| Album id | Title | What it is for |
|---|---|---|
| `al-orchard` | Orchard Suite | multi-disc album B: discs in sub-directories with subtitles, folder `cover.jpg`, Ogg Vorbis, oldest year (1965) |
| `al-harbour` | Harbour Lights | multi-disc album A: both discs in one directory with subtitles, embedded cover, FLAC, full replay gain |
| `al-comp-va` | Summer Tape | compilation with album-artist tag "Various Artists", embedded PNG cover |
| `al-comp-noaa` | Midnight Mixtape | compilation, no album-artist tag, compilation flag set |
| `al-comp-bare` | Rainy Day Sampler | mixed artists, no album-artist tag, no compilation flag |
| `al-duo` | Two Windows | album by two artists (two-valued album-artist tag) |
| `al-reserved` | Sparks & Embers + Ashes #3 (100% Live) | `& + # %`, double quote and apostrophe in names and paths, folder cover |
| `al-accents` | Café Nocturne | accents; explicit disc number 1 on a one-disc album |
| `al-cyrillic` | Тихие Огни | Cyrillic |
| `al-japanese` | 夜明けの地図 | Japanese |
| `al-formats` | Format Sampler | one 10-second track in each of FLAC, MP3, Ogg Vorbis, Opus, M4A (AAC), WAV and WMA (the container the phone cannot play) |
| `al-lyrics` | Words Without Music | embedded lyrics, `.lrc` with timings, `.txt`, both embedded and `.lrc` (different wording), none |
| `al-long` | Long Road Home | the 12-minute track |
| `al-single` | Lone Single | its track sits in the library root |
| `al-loose` | Loose Ends | one track each without title, without year, without genre, and a complete control |
| `al-noartist` | Orphans | a track with no artist and no album-artist tag |
| `al-shorts` | Short Cuts | 600 one-second tracks (`gf-shorts`), genre "Test Tone" |

Also one track without an album tag (`t-noalbum-01`). Playlists: `pl-road-trip`,
`pl-twice-told` (duplicate entry, also delivered as a file), `pl-special-name` (reserved
characters in the name), `pl-six-hundred` (600 entries), `pl-smart-recent` (Navidrome
smart playlist `.nsp`), `pl-empty`.

## Conventions

- **Ids** are stable and never reused or renumbered: `ar-` artists, `al-` albums,
  `t-` tracks, `gf-` generated folders, `pl-` playlists, `art-` artwork, `ly-` lyrics.
  Tests refer to dataset content by id and read names, counts and numbers from these
  files, never from literals.
- **Paths** are relative to the library root, use `/`, are Unicode NFC, and `.` is the root
  itself. Quotes appear in tags only, never in file names.
- **Missing tags**: `null` (title, year, disc, track) or `[]` (artists, album artists,
  genres) means the tag is not written.
- **Album-level fields** (album artists, compilation flag, folder, discs, folder cover) are
  declared once on the album and repeated by each of its tracks; the check fails when they
  disagree.
- **The folder of 600 tracks** is a rule (`generated_folders`): a count, an id pattern, a
  path pattern and a title pattern with `{track:03d}`, not 600 entries. Ids are
  `t-short-001` to `t-short-600`.
- **Smart playlist**: `match` (`field: year`, `op: in_range`, `value: [2010, 2019]`) is
  neutral; the generator (DOCKER-003) renders it as a Navidrome `.nsp`
  (`{"all": [{"inTheRange": {"year": [2010, 2019]}}]}`); the evidence does not give the exact
  syntax, so the first Navidrome import settles it. The expected 14 tracks are computed from
  the spec by `check-spec.rb`.

## For the generator (DOCKER-003)

Read `spec.yaml` and write, under `dataset/out/music/`: each track at its `path` in its
`format` with the tags of `generation.tags`, the embedded cover, the `.lrc` / `.txt`
side-car files and the playlist files the entries ask for, and the folder covers; the 600
generated tracks by the rule; then `manifest.json` (path, SHA-256, duration, format,
dataset version). Multi-valued fields (artists, album artists, genres) are written as
repeated tag values where the container allows it. `generation` in the spec fixes only
what tests depend on; the encoder options are DOCKER-003's to choose.

## Generating

```sh
tools/api-compat/dataset/generate.sh           # build the image if needed, write out/, validate
tools/api-compat/dataset/generate.sh verify    # re-hash out/, regenerate elsewhere, compare manifests
tools/api-compat/dataset/generate.sh image     # only build the image
DATASET_PLATFORM=linux/amd64 tools/api-compat/dataset/generate.sh   # other architecture (emulated)
```

Needs Docker and nothing else (no ffmpeg or Python on the host). The image
`cithara-test-dataset-gen:<dataset version>` is built from `Dockerfile` with an empty build
context; the run mounts this folder read-only, has no network, writes as the calling user and
is removed afterwards (`--rm`). `DATASET_OUT` moves the output (default `out/`, git-ignored).
On arm64 a full run takes about 15 seconds; emulated amd64 about 40 seconds to 2 minutes.

What it writes, all under `out/`:

| Path | Content |
|---|---|
| `music/` | the library the servers scan: 663 audio files, 5 `cover.jpg` (one in **every** directory that holds tracks of an album with a folder cover, so both disc folders of `al-orchard`), the `.lrc` / `.txt` side-cars next to their tracks, `Playlists/Twice Told.m3u8` and the Navidrome smart playlist `Playlists/Recent Releases.nsp` |
| `manifest.json` | one entry per file: `path`, `sha256`, `size`, `kind`, `format`, `codec`, `duration_s`, `track_id`, `compare`, `pcm_sha256`; plus the dataset name and version, the tool versions and totals. No time stamp. Schema: `manifest.schema.json` |

Total output: 23.5 MB (673 files; `du` says 25 MB). Counts per format equal `expected.yaml`
(`tracks_by_format`: flac 14, m4a 8, mp3 624, ogg 10, opus 5, wav 1, wma 1).

How the files are made:

- **Tones**: `sine` filter, frequency from the spec's rule (220 + 7 * ordinal Hz, or
  300 + n Hz in the generated folder), 44.1 kHz mono; Opus is generated at 48 kHz mono
  because Opus has no 44.1 kHz mode. Durations are the spec's `duration_s`; the MP3 encoder
  works in whole frames, so MP3 files come out up to 0.02 s short (the 12-minute track
  is 719.987 s, the "one-second" tracks 0.993 s).
- **Tags**: FLAC, Ogg and Opus: Vorbis comments, repeated for multi-valued fields; MP3:
  ID3v2.4 with a null-separated list in `TPE1`, `TPE2`, `TCON`; M4A: several values in one
  `©ART` / `aART` / `©gen` atom; replay gain as `REPLAYGAIN_*` (Vorbis comments, ID3
  `TXXX`, MP4 free-form atoms); disc subtitle as `DISCSUBTITLE` / `TSST`. All with
  `mutagen`, no padding. WAV (RIFF INFO) and WMA (ASF) get their few tags from ffmpeg;
  the container has no repeated value, so multi-valued fields would be joined with `; `
  (no WAV or WMA track of this dataset has one). The only album with two album artists
  is `al-duo`, which is M4A (not FLAC): ffprobe shows its first value only, mutagen shows
  both. Two genres are written on FLAC, Ogg, Opus and MP3 tracks as well.
- **Art**: a flat colour derived from the id with the label drawn by ffmpeg (DejaVu Sans
  Bold); embedded as front cover (APIC, FLAC picture, `covr`), never downloaded.
- **Lyrics**: embedded as `USLT` / `LYRICS` from the entry's `plain` lines; `<base>.lrc`
  with `[mm:ss.xx]` lines from `timed`; `<base>.txt` with the `plain` lines.
- **Playlists**: `.m3u8` is UTF-8, `#EXTINF` lines, paths relative to the library root, as
  the spec says (a server that resolves relative paths from the playlist's own folder,
  `Playlists/`, needs `../` in front: DOCKER-004 / the Navidrome task decides). How each
  server resolves the relative paths of `Twice Told.m3u8` is not yet verified (the server
  import tasks check it). The `.nsp` is rendered from `match` (`in_range` becomes
  `inTheRange`).
- **Names**: every path and tag value is normalised to NFC.
- Every file and folder under `music/` has the modification time 2020-01-01 00:00 UTC.

### Pinned tools

| What | Pinned to |
|---|---|
| Base image | `debian:bookworm-slim@sha256:e67eeead736ff7bbe258ef088bff683635c561b1fcfefad0806c1df4ab49ce0e` (multi-architecture index) |
| Debian archive | `snapshot.debian.org`, 2026-03-01T00:00:00Z, so even unlisted dependencies are fixed |
| ffmpeg | 7:5.1.8-0+deb12u1 (libshine, libvorbis, native opus / aac / flac / wmav2 / mjpeg encoders) |
| Python | 3.11.2-1+b1, python3-mutagen 1.46.0-1, python3-yaml 6.0-3+b2, python3-jsonschema 4.10.3-1 |
| Font | fonts-dejavu-core 2.37-6 |

Python libraries come from the Debian snapshot, not from PyPI with hashes: the same pinned
source on both architectures. To move to newer tools, change the snapshot date and the
versions together, regenerate, compare, and raise `dataset.version` if a hash changed.

### Determinism

No clock, no randomness, no network. ffmpeg runs single-threaded with `-fflags +bitexact
-flags +bitexact -map_metadata -1` (no encoder string, fixed Ogg serial numbers, no creation
times) and **`-cpuflags 0`**: without it the SIMD code of the architecture changed the JPEG
covers, FLAC (with embedded cover) and AAC bytes between arm64 and amd64. Encoders were
chosen by measurement on both architectures:

| Format | Encoder | Why |
|---|---|---|
| FLAC, WAV, WMA, M4A (AAC) | ffmpeg native `flac`, `pcm_s16le`, `wmav2`, `aac` | identical bytes on arm64 and amd64 with `-cpuflags 0` |
| MP3 | `libshine` (fixed point) | `libmp3lame` differed on every one of the 624 files |
| Opus | ffmpeg native `opus` (`-strict -2`, experimental) | `libopus` differed on all 5 files |
| Ogg Vorbis | `libvorbis` | ffmpeg's own Vorbis encoder is stereo only; the spec wants mono |

### Measured reproducibility (dataset version 1)

| | manifest SHA-256 |
|---|---|
| arm64, run 1 and run 2 (identical) | `16d8487044e0781bf76c85edfe3a293a8ed7c86ad3a77a851f67c6946c8acd14` |
| amd64 (emulated) | `41da93e83af21366c94d546ce5e99056a056ce43ff763dbaba707f9a675fc97c` |

arm64 against amd64, per format (files identical by bytes / total): FLAC 14/14, M4A 8/8,
MP3 624/624, Opus 5/5, WAV 1/1, WMA 1/1, JPEG covers 5/5, `.lrc` 2/2, `.txt` 1/1, `.m3u8` 1/1,
`.nsp` 1/1, **Ogg Vorbis 0/10**. 663 of 673 files are identical across architectures; the
manifests differ only in the 10 Ogg files.

**Documented exception: Ogg Vorbis.** libvorbis does float arithmetic of its own, and its
bytes and its decoded samples differ between arm64 and amd64 (same encoder, same input).
In the manifest those files have `"compare": "decoded"`: `generate.sh verify` compares
their `pcm_sha256` (ffmpeg decodes the first audio stream to 16-bit PCM and hashes it)
instead of their bytes. On one machine that is the same result as comparing bytes; it is
what keeps the check meaningful when the bytes legitimately move (a rebuilt image with a
newer libvorbis, another CPU family). It does not make Ogg files comparable *between*
architectures: generate and verify the dataset on one architecture, or accept that the ten
`.ogg` files (the Orchard Suite and Cyrillic albums and the Vorbis sampler track) differ.

Nothing else in the dataset depends on the architecture.

`verify` has three steps: out/ against its own manifest (every file re-hashed, no extra
file), regeneration into a temporary folder inside `out/` (removed afterwards), comparison of
the two manifests with a per-format table.

## For the suites and the readiness script

- `wait-ready.sh` (DOCKER-011) compares album and song counts with `counts` plus the
  server's `count_adjustments`. `documented_delta` is the sum of the settled (numeric)
  components, from the evidence notes or from a live run; a component with
  `delta: unknown` is reported, not enforced, until a run settles it and the value is
  written here. Song counts are the songs reachable through albums (the sum of `getAlbum`),
  so a song that belongs to no album (LMS) is an adjustment.
- `per_server` entries and `count_adjustments` components carry a `status`:
  - `documented`: the evidence note states it, cited as file plus line or section;
  - `none-documented`: the note describes the area and lists no difference;
  - `unknown`: the note does not settle it, `settled_by` says what will. Nothing is guessed;
  - `observed`: measured in a live run. `observed_in` (required) names the run: task, date,
    server version, image digest prefix and method, for example "DOCKER-011 live run
    2026-11-25, wait-ready.sh --details, Navidrome 0.64.2 sha256:38dc2727bfcf". A count
    delta must be numeric. `evidence` is optional and, when present, is cited as above.
- Citations name notes under `docs/api/evidence/`, which is part of the planning package
  and not tracked by this repository.
- Airsonic Advanced is no longer a target; only the five servers appear.

## Changing the dataset

A change that alters any id, path, tag or count is a new dataset version: raise
`dataset.version` in `spec.yaml` and `dataset_version` in `expected.yaml` together, and
regenerate `dataset/out/`. Adding a case adds its key to `REQUIRED_CASES` in
`check-spec.rb` and its ids to the `cases` map. Run the check before committing.
