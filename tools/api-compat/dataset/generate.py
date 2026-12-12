#!/usr/bin/env python3
"""Deterministic generator of the Cithara API compatibility test dataset (DOCKER-003).

Runs inside the pinned generator image (see Dockerfile); generate.sh is the entry point.
No network, no clock, no randomness: every tone, tag and image is a pure function of
spec.yaml, so the same spec gives the same files.

Sub-commands
  build     spec.yaml -> <out>/music/** and <out>/manifest.json
  validate  check <out>/manifest.json against manifest.schema.json and re-hash the files
  compare   compare two manifests (generate.sh verify; also used to compare architectures)

The rules come from the `generation:` block of spec.yaml; the encoder options are here.
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import unicodedata

import yaml

# ---------------------------------------------------------------------------
# Fixed choices
# ---------------------------------------------------------------------------

# Every file and directory under music/ gets this modification time (2020-01-01 UTC).
FIXED_MTIME = 1577836800

FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

# Per format: sample rate of the generated tone and the encoder arguments.
# Opus only accepts 48 kHz (and divisors), so its tone is generated at 48 kHz instead of
# being resampled: a resampler is one more place where CPU architectures may differ.
FORMATS = {
    "flac": {"rate": 44100, "args": ["-c:a", "flac", "-compression_level", "5"]},
    # libshine is a fixed-point (integer) MP3 encoder: its bytes do not depend on the CPU.
    # libmp3lame (float) gave different bytes on arm64 and amd64 for every file.
    "mp3": {"rate": 44100, "args": ["-c:a", "libshine", "-b:a", "64k", "-write_id3v2", "0"]},
    "ogg": {"rate": 44100, "args": ["-c:a", "libvorbis", "-q:a", "1"]},
    # ffmpeg's own Opus encoder (marked experimental, hence -strict -2): plain C, the same
    # bytes on arm64 and amd64. libopus gave different bytes on the two.
    "opus": {"rate": 48000, "args": ["-strict", "-2", "-c:a", "opus", "-b:a", "48k"]},
    "m4a": {"rate": 44100, "args": ["-c:a", "aac", "-b:a", "64k"]},
    "wav": {"rate": 44100, "args": ["-c:a", "pcm_s16le", "-write_bext", "0"]},
    "wma": {"rate": 44100, "args": ["-c:a", "wmav2", "-b:a", "64k"]},
}

# Formats whose files are compared by bytes (sha256). Any other audio format is compared
# by its decoded PCM (pcm_sha256). The set is what was measured on arm64 and amd64 (see
# README "Generating"); an entry is removed from it when a measurement shows a difference.
# Ogg Vorbis is the exception: libvorbis (float) gives different bytes, and different
# decoded samples, on the two architectures. ffmpeg's own Vorbis encoder is stereo only,
# and the spec wants mono, so libvorbis stays and the format is compared by decoded content.
BYTE_REPRODUCIBLE = {"flac", "mp3", "opus", "m4a", "wav", "wma"}

# Navidrome smart-playlist operators for the neutral operators of spec.yaml.
NSP_OPS = {
    "is": "is",
    "is_not": "isNot",
    "contains": "contains",
    "gt": "gt",
    "lt": "lt",
    "in_range": "inTheRange",
}


def nfc(s):
    return unicodedata.normalize("NFC", s)


def run(cmd, **kw):
    return subprocess.run(cmd, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, **kw)


# ---------------------------------------------------------------------------
# Spec expansion
# ---------------------------------------------------------------------------


def load_spec(path):
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f)


def expand(spec):
    """Return the list of track dicts (hand-specified, then generated) with names resolved."""
    artists = {a["id"]: nfc(a["name"]) for a in spec["artists"]}
    albums = {a["id"]: a for a in spec["albums"]}
    lyrics = {ly["id"]: ly for ly in spec.get("lyrics", [])}
    art = {a["id"]: a for a in spec["artwork"]}
    tone_base = 220
    out = []

    def build(t, tone_hz, ordinal):
        album = albums.get(t["album"]) if t.get("album") else None
        disc_sub = None
        if album and t.get("disc") is not None:
            for d in album.get("discs") or []:
                if d["number"] == t["disc"]:
                    disc_sub = d.get("subtitle")
        ly = None
        if t.get("lyrics"):
            ly = {"entry": lyrics[t["lyrics"]["ref"]], "sources": list(t["lyrics"]["sources"])}
        return {
            "id": t["id"],
            "ordinal": ordinal,
            "path": nfc(t["path"]),
            "format": t["format"],
            "duration_s": t["duration_s"],
            "tone_hz": tone_hz,
            "title": nfc(t["title"]) if t.get("title") else None,
            "artists": [artists[a] for a in t.get("artists") or []],
            "album_artists": [artists[a] for a in t.get("album_artists") or []],
            "album": nfc(album["title"]) if album else None,
            "album_id": t.get("album"),
            "compilation": bool(t.get("compilation")),
            "disc": t.get("disc"),
            "disc_subtitle": nfc(disc_sub) if disc_sub else None,
            "track": t.get("track"),
            "year": t.get("year"),
            "genres": [nfc(g) for g in t.get("genres") or []],
            "replay_gain": t.get("replay_gain"),
            "lyrics": ly,
            "cover": art[t["embedded_cover"]] if t.get("embedded_cover") else None,
        }

    for i, t in enumerate(spec["tracks"]):
        tone = t.get("tone_hz", tone_base + 7 * i)
        out.append(build(t, tone, i))

    for g in spec.get("generated_folders", []):
        for n in range(g["track_from"], g["track_from"] + g["count"]):
            sub = lambda p: p.replace("{track:03d}", "%03d" % n)  # noqa: E731
            t = {
                "id": sub(g["id_pattern"]),
                "path": g["folder"] + "/" + sub(g["path_pattern"]),
                "album": g["album"],
                "title": sub(g["title_pattern"]),
                "artists": g["artists"],
                "album_artists": g["album_artists"],
                "compilation": g["compilation"],
                "disc": g["disc"],
                "track": n,
                "year": g["year"],
                "genres": g["genres"],
                "format": g["format"],
                "duration_s": g["duration_s"],
            }
            out.append(build(t, g["tone_hz_base"] + n, None))
    return out


# ---------------------------------------------------------------------------
# Artwork
# ---------------------------------------------------------------------------


def art_colour(art_id):
    """A flat colour derived from the id, kept mid-range so the white label reads."""
    h = hashlib.sha256(art_id.encode("utf-8")).digest()
    r, g, b = (64 + h[i] % 128 for i in range(3))
    return "0x%02X%02X%02X" % (r, g, b)


def render_art(art, tmpdir):
    """Render one artwork entry with ffmpeg (flat colour plus the label); return the bytes."""
    size = art["size_px"]
    fmt = art["image_format"]
    ext = "jpg" if fmt == "jpeg" else "png"
    dst = os.path.join(tmpdir, "%s.%s" % (art["id"], ext))
    label = art["label"].replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'")
    vf = (
        "drawtext=fontfile=%s:text='%s':fontcolor=white:fontsize=%d:x=(w-text_w)/2:y=(h-text_h)/2,"
        % (FONT, label, size // 12)
    )
    vf += "format=yuvj420p" if fmt == "jpeg" else "format=rgb24"
    codec = ["-c:v", "mjpeg", "-q:v", "3"] if fmt == "jpeg" else ["-c:v", "png", "-compression_level", "9"]
    cmd = [
        "ffmpeg", "-nostdin", "-v", "error", "-cpuflags", "0", "-y", "-threads", "1",
        "-fflags", "+bitexact", "-flags", "+bitexact",
        "-f", "lavfi", "-i", "color=c=%s:s=%dx%d:d=1" % (art_colour(art["id"]), size, size),
        "-vf", vf, "-frames:v", "1", "-map_metadata", "-1",
        "-fflags", "+bitexact", "-flags:v", "+bitexact",
    ] + codec + [dst]
    run(cmd)
    with open(dst, "rb") as f:
        return f.read()


# ---------------------------------------------------------------------------
# Audio
# ---------------------------------------------------------------------------


def fmt3(v):
    return "%.2f" % v


def lyrics_plain(ly):
    e = ly["entry"]
    lines = e.get("plain") or [x["text"] for x in e.get("timed", [])]
    return nfc("\n".join(lines))


def lrc_text(entry):
    rows = []
    for x in entry["timed"]:
        cs = int(round(x["at_s"] * 100))
        rows.append("[%02d:%02d.%02d]%s" % (cs // 6000, (cs // 100) % 60, cs % 100, nfc(x["text"])))
    return "\n".join(rows) + "\n"


def encode(t, dst):
    """Generate the tone and encode it to dst. Tags written by ffmpeg only for wav and wma."""
    f = FORMATS[t["format"]]
    src = "sine=frequency=%d:sample_rate=%d:duration=%d" % (t["tone_hz"], f["rate"], t["duration_s"])
    cmd = [
        "ffmpeg", "-nostdin", "-v", "error", "-cpuflags", "0", "-y", "-threads", "1",
        "-fflags", "+bitexact", "-flags", "+bitexact",
        "-f", "lavfi", "-i", src, "-ac", "1", "-map", "0:a", "-map_metadata", "-1",
        "-fflags", "+bitexact", "-flags:a", "+bitexact",
    ] + f["args"]
    if t["format"] in ("wav", "wma"):
        # No tag library for RIFF INFO / ASF here: ffmpeg writes the few tags these carry.
        # Multi-valued fields are joined: the container has no repeated value.
        meta = {
            "title": t["title"],
            "artist": "; ".join(t["artists"]) or None,
            "album_artist": "; ".join(t["album_artists"]) or None,
            "album": t["album"],
            "track": str(t["track"]) if t["track"] is not None else None,
            "date": str(t["year"]) if t["year"] is not None else None,
            "genre": "; ".join(t["genres"]) or None,
        }
        for k, v in meta.items():
            if v:
                cmd += ["-metadata", "%s=%s" % (k, v)]
    cmd.append(dst)
    run(cmd)


def tag_id3(t, path, cover_bytes):
    from mutagen.id3 import APIC, ID3, TALB, TCMP, TCON, TDRC, TIT2, TPE1, TPE2, TPOS, TRCK, TSST, TXXX, USLT

    tags = ID3()
    if t["title"]:
        tags.add(TIT2(encoding=3, text=[t["title"]]))
    if t["artists"]:
        tags.add(TPE1(encoding=3, text=t["artists"]))
    if t["album_artists"]:
        tags.add(TPE2(encoding=3, text=t["album_artists"]))
    if t["album"]:
        tags.add(TALB(encoding=3, text=[t["album"]]))
    if t["compilation"]:
        tags.add(TCMP(encoding=3, text=["1"]))
    if t["disc"] is not None:
        tags.add(TPOS(encoding=3, text=[str(t["disc"])]))
    if t["disc_subtitle"]:
        tags.add(TSST(encoding=3, text=[t["disc_subtitle"]]))
    if t["track"] is not None:
        tags.add(TRCK(encoding=3, text=[str(t["track"])]))
    if t["year"] is not None:
        tags.add(TDRC(encoding=3, text=[str(t["year"])]))
    if t["genres"]:
        tags.add(TCON(encoding=3, text=t["genres"]))
    for k, v in replay_gain_pairs(t):
        tags.add(TXXX(encoding=3, desc=k, text=[v]))
    if t["lyrics"] and "embedded" in t["lyrics"]["sources"]:
        tags.add(USLT(encoding=3, lang=t["lyrics"]["entry"].get("language", "eng"), desc="", text=lyrics_plain(t["lyrics"])))
    if t["cover"]:
        mime = "image/jpeg" if t["cover"]["image_format"] == "jpeg" else "image/png"
        tags.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=cover_bytes))
    tags.save(path, v1=0, v2_version=4, padding=lambda info: 0)


def replay_gain_pairs(t):
    rg = t["replay_gain"]
    if not rg:
        return []
    pairs = []
    if "track_gain_db" in rg:
        pairs.append(("REPLAYGAIN_TRACK_GAIN", "%s dB" % fmt3(rg["track_gain_db"])))
    if "track_peak" in rg:
        pairs.append(("REPLAYGAIN_TRACK_PEAK", "%.6f" % rg["track_peak"]))
    if "album_gain_db" in rg:
        pairs.append(("REPLAYGAIN_ALBUM_GAIN", "%s dB" % fmt3(rg["album_gain_db"])))
    if "album_peak" in rg:
        pairs.append(("REPLAYGAIN_ALBUM_PEAK", "%.6f" % rg["album_peak"]))
    return pairs


def vorbis_fields(t):
    f = []
    if t["title"]:
        f.append(("TITLE", [t["title"]]))
    if t["artists"]:
        f.append(("ARTIST", t["artists"]))
    if t["album_artists"]:
        f.append(("ALBUMARTIST", t["album_artists"]))
    if t["album"]:
        f.append(("ALBUM", [t["album"]]))
    if t["compilation"]:
        f.append(("COMPILATION", ["1"]))
    if t["disc"] is not None:
        f.append(("DISCNUMBER", [str(t["disc"])]))
    if t["disc_subtitle"]:
        f.append(("DISCSUBTITLE", [t["disc_subtitle"]]))
    if t["track"] is not None:
        f.append(("TRACKNUMBER", [str(t["track"])]))
    if t["year"] is not None:
        f.append(("DATE", [str(t["year"])]))
    if t["genres"]:
        f.append(("GENRE", t["genres"]))
    for k, v in replay_gain_pairs(t):
        f.append((k, [v]))
    if t["lyrics"] and "embedded" in t["lyrics"]["sources"]:
        f.append(("LYRICS", [lyrics_plain(t["lyrics"])]))
    return f


def tag_flac(t, path, cover_bytes):
    from mutagen.flac import FLAC, Picture

    a = FLAC(path)
    a.clear()
    for k, v in vorbis_fields(t):
        a[k] = v
    if t["cover"]:
        p = Picture()
        p.type = 3
        p.mime = "image/jpeg" if t["cover"]["image_format"] == "jpeg" else "image/png"
        p.desc = "Cover"
        p.width = p.height = t["cover"]["size_px"]
        p.depth = 24
        p.data = cover_bytes
        a.clear_pictures()
        a.add_picture(p)
    a.save(padding=lambda info: 0)


def tag_ogg(t, path, cover_bytes, opus):
    import base64

    from mutagen.flac import Picture
    from mutagen.oggopus import OggOpus
    from mutagen.oggvorbis import OggVorbis

    a = OggOpus(path) if opus else OggVorbis(path)
    a.clear()
    for k, v in vorbis_fields(t):
        a[k] = v
    if t["cover"]:
        p = Picture()
        p.type = 3
        p.mime = "image/jpeg" if t["cover"]["image_format"] == "jpeg" else "image/png"
        p.desc = "Cover"
        p.width = p.height = t["cover"]["size_px"]
        p.depth = 24
        p.data = cover_bytes
        a["METADATA_BLOCK_PICTURE"] = [base64.b64encode(p.write()).decode("ascii")]
    a.save()


def tag_mp4(t, path, cover_bytes):
    from mutagen.mp4 import MP4, MP4Cover, MP4FreeForm

    a = MP4(path)
    a.clear()
    if t["title"]:
        a["\xa9nam"] = [t["title"]]
    if t["artists"]:
        a["\xa9ART"] = t["artists"]
    if t["album_artists"]:
        a["aART"] = t["album_artists"]
    if t["album"]:
        a["\xa9alb"] = [t["album"]]
    if t["compilation"]:
        a["cpil"] = True
    if t["disc"] is not None:
        a["disk"] = [(t["disc"], 0)]
    if t["disc_subtitle"]:
        a["----:com.apple.iTunes:DISCSUBTITLE"] = [MP4FreeForm(t["disc_subtitle"].encode("utf-8"))]
    if t["track"] is not None:
        a["trkn"] = [(t["track"], 0)]
    if t["year"] is not None:
        a["\xa9day"] = [str(t["year"])]
    if t["genres"]:
        a["\xa9gen"] = t["genres"]
    for k, v in replay_gain_pairs(t):
        a["----:com.apple.iTunes:" + k] = [MP4FreeForm(v.encode("utf-8"))]
    if t["lyrics"] and "embedded" in t["lyrics"]["sources"]:
        a["\xa9lyr"] = [lyrics_plain(t["lyrics"])]
    if t["cover"]:
        fmt = MP4Cover.FORMAT_JPEG if t["cover"]["image_format"] == "jpeg" else MP4Cover.FORMAT_PNG
        a["covr"] = [MP4Cover(cover_bytes, imageformat=fmt)]
    a.save(padding=lambda info: 0)


def make_track(t, music, covers):
    dst = os.path.join(music, t["path"])
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    encode(t, dst)
    cover = covers[t["cover"]["id"]] if t["cover"] else None
    fmt = t["format"]
    if fmt == "mp3":
        tag_id3(t, dst, cover)
    elif fmt == "flac":
        tag_flac(t, dst, cover)
    elif fmt == "ogg":
        tag_ogg(t, dst, cover, opus=False)
    elif fmt == "opus":
        tag_ogg(t, dst, cover, opus=True)
    elif fmt == "m4a":
        tag_mp4(t, dst, cover)
    # wav and wma: tags written by ffmpeg in encode()
    base = os.path.splitext(dst)[0]
    ly = t["lyrics"]
    if ly and "lrc" in ly["sources"]:
        with open(base + ".lrc", "w", encoding="utf-8", newline="\n") as f:
            f.write(lrc_text(ly["entry"]))
    if ly and "txt" in ly["sources"]:
        with open(base + ".txt", "w", encoding="utf-8", newline="\n") as f:
            f.write(lyrics_plain(ly) + "\n")


# ---------------------------------------------------------------------------
# Playlists
# ---------------------------------------------------------------------------


def write_playlists(spec, tracks, music):
    by_id = {t["id"]: t for t in tracks}
    for p in spec.get("playlists", []):
        delivery = p.get("delivery") or []
        if "file" in delivery and p["file"].endswith(".m3u8"):
            dst = os.path.join(music, nfc(p["file"]))
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            lines = ["#EXTM3U", "#PLAYLIST:" + nfc(p["name"])]
            for tid in p["entries"]:
                t = by_id[tid]
                label = " - ".join(x for x in ("; ".join(t["artists"]), t["title"] or os.path.basename(t["path"])) if x)
                lines.append("#EXTINF:%d,%s" % (t["duration_s"], label))
                lines.append(t["path"])
            with open(dst, "w", encoding="utf-8", newline="\n") as f:
                f.write("\n".join(lines) + "\n")
        if "nsp" in delivery:
            m = p["match"]
            dst = os.path.join(music, nfc(p["file"]))
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            doc = {
                "name": nfc(p["name"]),
                "comment": "Generated from the match rule of %s in spec.yaml" % p["id"],
                "all": [{NSP_OPS[m["op"]]: {m["field"]: m["value"]}}],
                "sort": m["field"],
                "order": "asc",
            }
            with open(dst, "w", encoding="utf-8", newline="\n") as f:
                f.write(json.dumps(doc, indent=2, ensure_ascii=False) + "\n")


# ---------------------------------------------------------------------------
# Manifest
# ---------------------------------------------------------------------------


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def probe(path):
    out = run([
        "ffprobe", "-v", "error", "-select_streams", "a:0",
        "-show_entries", "stream=codec_name:format=duration", "-of", "json", path,
    ]).stdout
    j = json.loads(out)
    return j["streams"][0]["codec_name"], round(float(j["format"]["duration"]), 3)


def pcm_sha256(path):
    out = run([
        "ffmpeg", "-nostdin", "-v", "error", "-cpuflags", "0", "-i", path, "-map", "0:a:0",
        "-c:a", "pcm_s16le", "-f", "hash", "-hash", "sha256", "-",
    ]).stdout.decode().strip()
    m = re.match(r"SHA256=([0-9a-f]{64})$", out)
    if not m:
        raise RuntimeError("unexpected hash output for %s: %r" % (path, out))
    return m.group(1)


def manifest_entry(rel, music, track):
    full = os.path.join(music, rel)
    ext = os.path.splitext(rel)[1].lstrip(".").lower()
    e = {"path": rel, "sha256": sha256_file(full), "size": os.path.getsize(full)}
    if track is not None:
        codec, dur = probe(full)
        e.update({
            "kind": "audio",
            "format": track["format"],
            "codec": codec,
            "duration_s": dur,
            "track_id": track["id"],
            "compare": "bytes" if track["format"] in BYTE_REPRODUCIBLE else "decoded",
            "pcm_sha256": pcm_sha256(full),
        })
    else:
        kind = {"jpg": "cover", "png": "cover", "lrc": "lyrics", "txt": "lyrics", "m3u8": "playlist", "nsp": "playlist"}[ext]
        e.update({"kind": kind, "format": ext, "codec": None, "duration_s": None, "track_id": None, "compare": "bytes", "pcm_sha256": None})
    return e


def tool_versions():
    ff = run(["ffmpeg", "-version"]).stdout.decode().splitlines()[0]
    import mutagen

    return {
        "ffmpeg": ff.split()[2],
        "mutagen": ".".join(str(x) for x in mutagen.version),
        "pyyaml": yaml.__version__,
    }


def list_files(music):
    rels = []
    for root, dirs, files in os.walk(music):
        dirs.sort()
        for n in files:
            rels.append(nfc(os.path.relpath(os.path.join(root, n), music).replace(os.sep, "/")))
    return sorted(rels)


def fix_mtimes(music):
    for root, dirs, files in os.walk(music, topdown=False):
        for n in files + dirs:
            os.utime(os.path.join(root, n), (FIXED_MTIME, FIXED_MTIME), follow_symlinks=False)
    os.utime(music, (FIXED_MTIME, FIXED_MTIME))


# ---------------------------------------------------------------------------
# Commands
# ---------------------------------------------------------------------------


def cmd_build(args):
    spec = load_spec(args.spec)
    tracks = expand(spec)
    music = os.path.join(args.out, "music")
    manifest_path = os.path.join(args.out, "manifest.json")
    # Only this generator's own output is removed.
    import shutil

    shutil.rmtree(music, ignore_errors=True)
    if os.path.exists(manifest_path):
        os.remove(manifest_path)
    os.makedirs(music)

    with tempfile.TemporaryDirectory() as tmp:
        covers = {a["id"]: render_art(a, tmp) for a in spec["artwork"]}
        workers = max(2, os.cpu_count() or 2)
        with concurrent.futures.ThreadPoolExecutor(workers) as ex:
            list(ex.map(lambda t: make_track(t, music, covers), tracks))

    # Folder covers: one file in every directory that holds tracks of the album.
    albums = {a["id"]: a for a in spec["albums"]}
    art = {a["id"]: a for a in spec["artwork"]}
    for aid, album in albums.items():
        if not album.get("folder_cover"):
            continue
        a = art[album["folder_cover"]]
        dirs = sorted({os.path.dirname(t["path"]) for t in tracks if t["album_id"] == aid})
        for d in dirs:
            with open(os.path.join(music, d, a["file"]), "wb") as f:
                f.write(covers[a["id"]])

    write_playlists(spec, tracks, music)
    fix_mtimes(music)

    by_path = {t["path"]: t for t in tracks}
    rels = list_files(music)
    with concurrent.futures.ThreadPoolExecutor(max(2, os.cpu_count() or 2)) as ex:
        entries = list(ex.map(lambda r: manifest_entry(r, music, by_path.get(r)), rels))
    manifest = {
        "dataset": {"name": spec["dataset"]["name"], "version": spec["dataset"]["version"]},
        "generator": tool_versions(),
        "totals": {"files": len(entries), "audio_files": sum(1 for e in entries if e["kind"] == "audio"),
                   "bytes": sum(e["size"] for e in entries)},
        "files": entries,
    }
    with open(manifest_path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, indent=2, ensure_ascii=False, sort_keys=True)
        f.write("\n")
    os.utime(manifest_path, (FIXED_MTIME, FIXED_MTIME))
    print("built %d files (%d audio), %d bytes" % (len(entries), manifest["totals"]["audio_files"], manifest["totals"]["bytes"]))
    return 0


def cmd_validate(args):
    import jsonschema

    with open(args.manifest, encoding="utf-8") as f:
        manifest = json.load(f)
    with open(args.schema, encoding="utf-8") as f:
        schema = json.load(f)
    jsonschema.validate(manifest, schema)
    music = os.path.join(os.path.dirname(args.manifest), "music")
    errors = []
    listed = set()
    for e in manifest["files"]:
        listed.add(e["path"])
        full = os.path.join(music, e["path"])
        if not os.path.isfile(full):
            errors.append("missing file: " + e["path"])
        elif sha256_file(full) != e["sha256"]:
            errors.append("sha256 differs from the manifest: " + e["path"])
    for r in list_files(music):
        if r not in listed:
            errors.append("file not in the manifest: " + r)
    for line in errors:
        print("ERROR:", line, file=sys.stderr)
    if errors:
        return 1
    print("manifest valid: %d files match their hashes" % len(manifest["files"]))
    return 0


def cmd_compare(args):
    with open(args.a, encoding="utf-8") as f:
        a = json.load(f)
    with open(args.b, encoding="utf-8") as f:
        b = json.load(f)
    diffs = []
    if a["dataset"] != b["dataset"]:
        diffs.append("dataset differs: %s vs %s" % (a["dataset"], b["dataset"]))
    if a["generator"] != b["generator"]:
        diffs.append("generator versions differ: %s vs %s" % (a["generator"], b["generator"]))
    fa = {e["path"]: e for e in a["files"]}
    fb = {e["path"]: e for e in b["files"]}
    for p in sorted(set(fa) - set(fb)):
        diffs.append("only in the first: " + p)
    for p in sorted(set(fb) - set(fa)):
        diffs.append("only in the second: " + p)
    # Per format: files identical by bytes, files identical by decoded content only, different.
    stats = {}
    for p in sorted(set(fa) & set(fb)):
        x, y = fa[p], fb[p]
        key = x["format"] if x["kind"] == "audio" else x["kind"] + ":" + x["format"]
        s = stats.setdefault(key, {"files": 0, "bytes_equal": 0, "decoded_only": 0, "different": 0})
        s["files"] += 1
        bytes_equal = x["sha256"] == y["sha256"]
        decoded_equal = x["pcm_sha256"] is not None and x["pcm_sha256"] == y["pcm_sha256"]
        if bytes_equal:
            s["bytes_equal"] += 1
        elif decoded_equal:
            s["decoded_only"] += 1
        else:
            s["different"] += 1
        if x["compare"] != y["compare"] or x["kind"] != y["kind"] or x["track_id"] != y["track_id"]:
            diffs.append("metadata differs: " + p)
        if x["compare"] == "bytes":
            if not bytes_equal:
                diffs.append("bytes differ: " + p)
        elif not decoded_equal:
            diffs.append("decoded content differs: " + p)
    if args.report:
        print("%-14s %6s %12s %13s %10s" % ("format", "files", "bytes-equal", "decoded-only", "different"))
        for k in sorted(stats):
            s = stats[k]
            print("%-14s %6d %12d %13d %10d" % (k, s["files"], s["bytes_equal"], s["decoded_only"], s["different"]))
    for line in diffs[:50]:
        print("DIFF:", line, file=sys.stderr)
    if len(diffs) > 50:
        print("DIFF: ... and %d more" % (len(diffs) - 50), file=sys.stderr)
    if diffs:
        return 1
    print("manifests agree (%d files)" % len(fa))
    return 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    b = sub.add_parser("build")
    b.add_argument("--spec", required=True)
    b.add_argument("--out", required=True)
    b.set_defaults(fn=cmd_build)
    v = sub.add_parser("validate")
    v.add_argument("--manifest", required=True)
    v.add_argument("--schema", required=True)
    v.set_defaults(fn=cmd_validate)
    c = sub.add_parser("compare")
    c.add_argument("a")
    c.add_argument("b")
    c.add_argument("--report", action="store_true", help="print the per-format table")
    c.set_defaults(fn=cmd_compare)
    args = ap.parse_args()
    return args.fn(args)


if __name__ == "__main__":
    sys.exit(main())
