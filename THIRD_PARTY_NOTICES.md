# Third-party notices

Cithara is distributed under the GNU General Public License version 3 (see [LICENSE](LICENSE)). It is derived from [Tempus](https://github.com/eddyizm/tempus) and [Tempo](https://github.com/CappielloAntonio/tempo), which are GPL-3.0 projects.

This file lists the third-party components that are shipped inside the app or committed to this repository, with their licences. Anything marked "not verified" could not be checked.

## FFmpeg decoder library

The repository contains one prebuilt binary, `libs/lib-decoder-ffmpeg-release.aar`. It adds an ALAC decoder to the player. See [bin/README.md](bin/README.md) for its SHA-256 and its origin.

- Contents of the AAR: the Media3 FFmpeg extension (`classes.jar`) and one native library, `libffmpegJNI.so`, for four ABIs: `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`.
- FFmpeg: built from commit [`bda1c6f1f9041910ec5b2c279a08861203a1c95c`](https://github.com/FFmpeg/FFmpeg/tree/bda1c6f1f9041910ec5b2c279a08861203a1c95c), with only the `alac` decoder enabled (see `bin/build.sh`).
- FFmpeg licence: LGPL-2.1-or-later. The Media3 build script (`build_ffmpeg.sh` at Media3 1.9.2) does not pass `--enable-gpl`, `--enable-version3` or `--enable-nonfree`, and `bin/build.sh` adds no other configure options, so no GPL or non-free parts are enabled. The licence text is in [`LICENSE.md` of that FFmpeg commit](https://github.com/FFmpeg/FFmpeg/blob/bda1c6f1f9041910ec5b2c279a08861203a1c95c/LICENSE.md). The corresponding FFmpeg source is available at the commit link above.
- Media3 FFmpeg extension: Apache-2.0 ([androidx/media](https://github.com/androidx/media/tree/1.9.2/libraries/decoder_ffmpeg)).
- Not verified: that the committed binary was built with exactly these options. It is inherited from Tempus and has not yet been rebuilt with `bin/build.sh` and compared byte for byte.

FFmpeg is linked statically into `libffmpegJNI.so`. Under the LGPL you may replace it: rebuild the library with `bin/build.sh` and put the result in `libs/`.

## Inter font

The files `app/src/main/res/font/inter_*.ttf` are the Inter typeface.

- Copyright 2020 The Inter Project Authors (https://github.com/rsms/inter)
- Licence: SIL Open Font License, Version 1.1. The full text and FAQ are at <https://openfontlicense.org>.

The font files carry this copyright notice and licence name in their own name tables.

## Libraries

These are the libraries declared in `app/build.gradle` (through `gradle/libs.versions.toml`) for the release runtime. Test-only and build-time tools are not listed.

- Versions are the ones Gradle resolves for the Play edition (`./gradlew :app:dependencies --configuration playReleaseRuntimeClasspath`), which can differ from the declared version. For example, Glide is declared as 4.16.0 and resolves to 5.0.9.
- Licences are those stated in each artifact's Maven POM (or its parent POM).
- Editions: Full, Libre and Play. The Libre edition excludes Cast and Billing.

| Library | Version | Licence | Editions |
|---|---|---|---|
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.3.21 | Apache-2.0 | Full, Libre, Play |
| `androidx.databinding:viewbinding` | 9.2.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.activity:activity` | 1.13.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.activity:activity-ktx` | 1.13.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.annotation:annotation` | 1.10.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.constraintlayout:constraintlayout` | 2.2.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.coordinatorlayout:coordinatorlayout` | 1.2.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.lifecycle:lifecycle-livedata-ktx` | 2.11.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.lifecycle:lifecycle-process` | 2.11.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.lifecycle:lifecycle-viewmodel-ktx` | 2.11.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.preference:preference-ktx` | 1.2.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.navigation:navigation-fragment-ktx` | 2.8.6 | Apache-2.0 | Full, Libre, Play |
| `androidx.navigation:navigation-ui-ktx` | 2.8.6 | Apache-2.0 | Full, Libre, Play |
| `androidx.recyclerview:recyclerview` | 1.4.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.room:room-runtime` | 2.8.5 | Apache-2.0 | Full, Libre, Play |
| `androidx.work:work-runtime-ktx` | 2.12.0 | Apache-2.0 | Full, Libre, Play |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.9.0 | Apache-2.0 | Full, Libre, Play |
| `org.jetbrains.kotlinx:kotlinx-serialization-core` | 1.8.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.core:core-splashscreen` | 1.0.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.appcompat:appcompat` | 1.7.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.swiperefreshlayout:swiperefreshlayout` | 1.2.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose:compose-bom` | 2026.08.00 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.runtime:runtime` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.ui:ui` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.ui:ui-graphics` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.ui:ui-tooling-preview` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.foundation:foundation` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.material3:material3` | 1.4.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.compose.runtime:runtime-livedata` | 1.12.0 | Apache-2.0 | Full, Libre, Play |
| `sh.calvin.reorderable:reorderable` | 3.1.0 | Apache-2.0 | Full, Libre, Play |
| `com.google.android.material:material` | 1.10.0 | Apache-2.0 | Full, Libre, Play |
| `com.github.bumptech.glide:glide` | 5.0.9 | BSD-2-Clause (POM: "Simplified BSD License") or Apache-2.0 | Full, Libre, Play |
| `com.github.bumptech.glide:annotations` | 5.0.9 | BSD-2-Clause (POM: "Simplified BSD License") or Apache-2.0 | Full, Libre, Play |
| `com.github.bumptech.glide:compose` | 1.0.0-beta10 | BSD-2-Clause (POM: "Simplified BSD License") or Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-session` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-common` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-exoplayer` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-inspector` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-ui` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-exoplayer-hls` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-datasource-okhttp` | 1.11.1 | Apache-2.0 | Full, Libre, Play |
| `androidx.mediarouter:mediarouter` | 1.8.1 | Apache-2.0 | Full, Libre, Play |
| `com.squareup.retrofit2:retrofit` | 2.11.0 | Apache-2.0 | Full, Libre, Play |
| `com.squareup.retrofit2:converter-gson` | 2.11.0 | Apache-2.0 | Full, Libre, Play |
| `com.squareup.okhttp3:logging-interceptor` | 5.0.0-alpha.14 | Apache-2.0 | Full, Libre, Play |
| `com.intuit.sdp:sdp-android` | 1.1.1 | MIT | Full, Libre, Play |
| `cat.ereza:customactivityoncrash` | 2.4.0 | Apache-2.0 | Full, Libre, Play |
| `com.facebook.shimmer:shimmer` | 0.5.0 | BSD-2-Clause | Full, Libre, Play |
| `org.jetbrains.kotlin:kotlin-metadata-jvm` | 2.3.21 | Apache-2.0 | Full, Libre, Play |
| `com.github.skydoves:colorpickerview` | 2.4.0 | Apache-2.0 | Full, Libre, Play |
| `androidx.media3:media3-cast` | 1.11.1 | Apache-2.0 | Full, Play |
| `com.android.billingclient:billing` | 9.1.0 | Android Software Development Kit License (Google terms) | Play |
| `org.jetbrains.kotlin:kotlin-parcelize-runtime` | 2.3.21 | Apache-2.0 | Full, Libre, Play |

Notes:

- Transitive dependencies are not listed one by one. `./gradlew :app:dependencies` shows the complete tree for each edition.
- `androidx.media3:media3-cast` brings in the Google Cast SDK (`com.google.android.gms:play-services-cast-framework` 22.1.0 and `play-services-cast`) in the Full and Play editions. Its POM names the Android Software Development Kit License. It is a proprietary Google SDK, not open source.
- `com.android.billingclient:billing` (Play Billing Library) is in the Play edition only. It is a proprietary Google SDK under the same licence.
- The Compose libraries get their versions from `androidx.compose:compose-bom` 2026.08.00.
- Where the Apache-2.0 licence applies, the text is at <https://www.apache.org/licenses/LICENSE-2.0>.
