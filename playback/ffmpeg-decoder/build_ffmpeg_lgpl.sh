#!/usr/bin/env bash
# Reproducible LGPL-2.1+ audio-only FFmpeg native decoder build for Media3 1.11.1.
# Produces 16 KB page-aligned libffmpegJNI.so for arm64-v8a and armeabi-v7a.
#
# Usage:
#   ./build_ffmpeg_lgpl.sh <path-to-android-ndk-r28b> [output-jniLibs-dir]
set -euo pipefail

NDK_PATH="${1:?Usage: $0 <NDK_PATH> [OUT_JNILIBS_DIR]}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${2:-${SCRIPT_DIR}/../src/main/jniLibs}"

HOST_TAG="${HOST_TAG:-linux-x86_64}"
TOOLCHAIN="${NDK_PATH}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
MAKE_BIN="${NDK_PATH}/prebuilt/${HOST_TAG}/bin/make"
if [[ ! -x "${MAKE_BIN}" ]]; then
  MAKE_BIN="make"
fi
API=21
JOBS="$(nproc 2>/dev/null || echo 4)"

FFMPEG_BRANCH="release/6.0"
WORK_DIR="${WORK_DIR:-/tmp/emberfin-ffmpeg-build}"
mkdir -p "${WORK_DIR}" "${OUT_DIR}/arm64-v8a" "${OUT_DIR}/armeabi-v7a"

if [[ ! -d "${WORK_DIR}/ffmpeg" ]]; then
  git clone --branch "${FFMPEG_BRANCH}" --depth 1 https://git.ffmpeg.org/ffmpeg.git "${WORK_DIR}/ffmpeg"
fi

# Strictly LGPL-2.1+ audio-only decoders (no --enable-gpl, no --enable-nonfree).
DECODERS=(
  dca
  truehd
  mlp
  ac3
  eac3
  flac
  alac
  opus
  vorbis
  aac
  mp3
  pcm_s16le
  pcm_s24le
  pcm_s32le
  pcm_f32le
  pcm_alaw
  pcm_mulaw
)

COMMON_FLAGS=(
  --target-os=android
  --enable-cross-compile
  --enable-static
  --disable-shared
  --enable-pic
  --disable-doc
  --disable-programs
  --disable-everything
  --disable-avdevice
  --disable-avformat
  --disable-swscale
  --disable-postproc
  --disable-avfilter
  --disable-symver
  --enable-swresample
  --disable-v4l2-m2m
  --disable-vulkan
  --extra-ldexeflags=-pie
)

for d in "${DECODERS[@]}"; do
  COMMON_FLAGS+=( "--enable-decoder=${d}" )
done

cd "${WORK_DIR}/ffmpeg"

# --- arm64-v8a ---
"${MAKE_BIN}" distclean >/dev/null 2>&1 || true
./configure \
  --libdir=android-libs/arm64-v8a \
  --arch=aarch64 \
  --cpu=armv8-a \
  --cc="${TOOLCHAIN}/aarch64-linux-android${API}-clang" \
  --cxx="${TOOLCHAIN}/aarch64-linux-android${API}-clang++" \
  --nm="${TOOLCHAIN}/llvm-nm" \
  --ar="${TOOLCHAIN}/llvm-ar" \
  --ranlib="${TOOLCHAIN}/llvm-ranlib" \
  --strip="${TOOLCHAIN}/llvm-strip" \
  "${COMMON_FLAGS[@]}"
"${MAKE_BIN}" -j"${JOBS}"
"${MAKE_BIN}" install-libs

"${TOOLCHAIN}/aarch64-linux-android${API}-clang++" \
  -std=c++11 -O2 -fPIC -shared -static-libstdc++ \
  -fvisibility=hidden -fvisibility-inlines-hidden \
  -I"${WORK_DIR}/ffmpeg" \
  "${SCRIPT_DIR}/ffmpeg_jni.cc" \
  android-libs/arm64-v8a/libswresample.a \
  android-libs/arm64-v8a/libavcodec.a \
  android-libs/arm64-v8a/libavutil.a \
  -llog -landroid -lm \
  -Wl,-Bsymbolic -Wl,-z,max-page-size=16384 \
  -o "${OUT_DIR}/arm64-v8a/libffmpegJNI.so"
"${TOOLCHAIN}/llvm-strip" --strip-unneeded "${OUT_DIR}/arm64-v8a/libffmpegJNI.so"

# --- armeabi-v7a ---
"${MAKE_BIN}" distclean >/dev/null 2>&1 || true
./configure \
  --libdir=android-libs/armeabi-v7a \
  --arch=arm \
  --cpu=armv7-a \
  --cc="${TOOLCHAIN}/armv7a-linux-androideabi${API}-clang" \
  --cxx="${TOOLCHAIN}/armv7a-linux-androideabi${API}-clang++" \
  --nm="${TOOLCHAIN}/llvm-nm" \
  --ar="${TOOLCHAIN}/llvm-ar" \
  --ranlib="${TOOLCHAIN}/llvm-ranlib" \
  --strip="${TOOLCHAIN}/llvm-strip" \
  --extra-cflags="-march=armv7-a -mfloat-abi=softfp" \
  "${COMMON_FLAGS[@]}"
"${MAKE_BIN}" -j"${JOBS}"
"${MAKE_BIN}" install-libs

"${TOOLCHAIN}/armv7a-linux-androideabi${API}-clang++" \
  -std=c++11 -O2 -fPIC -shared -static-libstdc++ \
  -fvisibility=hidden -fvisibility-inlines-hidden \
  -I"${WORK_DIR}/ffmpeg" \
  "${SCRIPT_DIR}/ffmpeg_jni.cc" \
  android-libs/armeabi-v7a/libswresample.a \
  android-libs/armeabi-v7a/libavcodec.a \
  android-libs/armeabi-v7a/libavutil.a \
  -llog -landroid -lm \
  -Wl,--fix-cortex-a8 -Wl,-z,max-page-size=16384 \
  -o "${OUT_DIR}/armeabi-v7a/libffmpegJNI.so"
"${TOOLCHAIN}/llvm-strip" --strip-unneeded "${OUT_DIR}/armeabi-v7a/libffmpegJNI.so"

echo "Built LGPL libffmpegJNI.so for arm64-v8a and armeabi-v7a in ${OUT_DIR}"
