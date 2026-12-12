Build ffmpeg .aar lib in container

```
mkdir ./output
podman build -t ffmpeg-aar-builder .
podman run --rm -v ./output:/build/output ffmpeg-aar-builder /build/build.sh
```
resulting file can be copied to the libs dir. 
This file should be a match to what is generated in the fdroid build. (need to test and validate)

## Committed library

The repository contains one prebuilt binary: `libs/lib-decoder-ffmpeg-release.aar`.

- SHA-256: `ea6ae4295169783f030b91a920ec390558f01e45863ab5c283d531e1f9ce788d`
- Origin: inherited unchanged from Tempus at the fork point.
- Status: it has not yet been rebuilt with this recipe and compared byte for byte.

What the recipe pins (see `build.sh`):

- FFmpeg commit `bda1c6f1f9041910ec5b2c279a08861203a1c95c`.
- Media3 version `1.9.2`, whose `build_ffmpeg.sh` configures FFmpeg.
- Enabled decoders: `alac` only.
- Android NDK `29.0.14206865`, Android API level 24.
- Reproducibility flags: `SOURCE_DATE_EPOCH=0`, no build ID, fixed archive flags.

The licences of the library and of FFmpeg are in [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md).
