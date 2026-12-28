# Media3 FFmpeg Audio Decoder (LGPL-2.1+)

This directory contains the reproducible build script and JNI glue for Emberfin's bundled
`libffmpegJNI.so` native audio decoder (`playback/src/main/jniLibs/<abi>/libffmpegJNI.so`),
paired with the Apache-2.0 Media3 `1.11.1` `decoder_ffmpeg` Java wrapper in
`playback/src/main/java/androidx/media3/decoder/ffmpeg/`.

## Build Provenance & Compliance

- **Media3 source tag:** `1.11.1` (`libraries/decoder_ffmpeg`)
- **FFmpeg source branch:** `release/6.0` (https://git.ffmpeg.org/ffmpeg.git)
- **Android NDK:** `28.1.13356709` (`r28b`)
- **ABIs:** `arm64-v8a`, `armeabi-v7a`
- **ELF page alignment:** 16 KB (`-Wl,-z,max-page-size=16384` on all `PT_LOAD` segments)
- **C++ runtime:** `-static-libstdc++` (no external `libc++_shared.so` runtime dependency)
- **License:** **LGPL-2.1-or-later** (`LICENSE.LGPLv2.1`). Built with `--disable-everything` and
  strictly audio-only decoders (`dca`, `truehd`, `mlp`, `ac3`, `eac3`, `flac`, `alac`, `opus`,
  `vorbis`, `aac`, `mp3`, `pcm_s16le`, `pcm_s24le`, `pcm_s32le`, `pcm_f32le`, `pcm_alaw`,
  `pcm_mulaw`) plus `swresample` / `avutil` / `avcodec`. `--enable-gpl` and `--enable-nonfree`
  are **not** enabled.

## Reproducing the Prebuilt `.so` Libraries

```bash
./build_ffmpeg_lgpl.sh /path/to/android-ndk-r28b
```

Note: `libffmpegJNI.so` is loaded dynamically at runtime via `System.loadLibrary("ffmpegJNI")`
from `FfmpegLibrary`. Anyone wanting to replace the LGPL FFmpeg portion can rebuild
`libffmpegJNI.so` with `build_ffmpeg_lgpl.sh` and repackage the APK or update
`playback/src/main/jniLibs/`.
