#!/usr/bin/env bash
set -euo pipefail

# Build the optional, ARMv7-only Fire TV Cube 3 library that measures where a 4K film's color sits.
# FFmpeg is the same version as in build-firetv-audio.sh, here with its HEVC decoder only (LGPL parts). dav1d (BSD) decodes AV1.
# Needs CMake, Meson and Ninja besides the NDK.
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}"
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
build_root="${CHROMA_BUILD_ROOT:-$repo_dir/.build/firetv-chroma}"
ffmpeg_dir="${FFMPEG_SOURCE_DIR:-$build_root/ffmpeg}"
dav1d_dir="${DAV1D_SOURCE_DIR:-$build_root/dav1d}"
# Gradle provides the release variant's generated JNI directory. A manual build is for Fire TV debug only.
output_dir="${CHROMA_JNI_DIR:-$repo_dir/app/src/firetvDebug/jniLibs}/armeabi-v7a"
for tool in cmake meson ninja make git; do
    command -v "$tool" >/dev/null || { echo "Missing $tool on PATH for the chroma build" >&2; exit 1; }
done
toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64/bin"
if [ ! -d "$ffmpeg_dir/.git" ]; then
    git clone --depth 1 --branch n9.0 https://github.com/FFmpeg/FFmpeg.git "$ffmpeg_dir"
fi
[ "$(git -C "$ffmpeg_dir" rev-parse HEAD)" = d32b387f2b0a484599d4587d651891f0c63c4238 ]
if [ ! -d "$dav1d_dir/.git" ]; then
    git clone --depth 1 --branch 1.6.0 https://github.com/videolan/dav1d.git "$dav1d_dir"
fi
[ "$(git -C "$dav1d_dir" rev-parse HEAD)" = fea5342874fecce9020b0580073962b1e4999b15 ]
mkdir -p "$build_root/ffmpeg-build" "$output_dir"
cd "$build_root/ffmpeg-build"
"$ffmpeg_dir/configure" --prefix="$build_root/install" --target-os=android --arch=armv7-a --cpu=armv7-a \
    --enable-cross-compile --cross-prefix="$toolchain/llvm-" --cc="$toolchain/armv7a-linux-androideabi26-clang" \
    --nm="$toolchain/llvm-nm" --ar="$toolchain/llvm-ar" --ranlib="$toolchain/llvm-ranlib" --strip="$toolchain/llvm-strip" \
    --enable-pic --enable-static --disable-shared --disable-programs --disable-doc --disable-debug \
    --disable-everything --disable-autodetect --disable-avdevice --disable-avfilter --disable-avformat \
    --disable-swresample --disable-swscale --disable-network --enable-decoder=hevc
make -j "${CHROMA_BUILD_JOBS:-4}" install
cat > "$build_root/android.meson" <<EOF
[binaries]
c = '$toolchain/armv7a-linux-androideabi26-clang'
ar = '$toolchain/llvm-ar'
strip = '$toolchain/llvm-strip'
[properties]
needs_exe_wrapper = true
[host_machine]
system = 'android'
cpu_family = 'arm'
cpu = 'armv7-a'
endian = 'little'
EOF
[ -f "$build_root/dav1d-build/build.ninja" ] || meson setup "$build_root/dav1d-build" "$dav1d_dir" --cross-file "$build_root/android.meson" --prefix "$build_root/install" \
    --libdir lib --buildtype release --default-library static -Dlogging=false \
    -Denable_tools=false -Denable_tests=false -Denable_examples=false
ninja -C "$build_root/dav1d-build" -j "${CHROMA_BUILD_JOBS:-4}" install
cmake -S "$repo_dir/native/chroma" -B "$build_root/native" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=armeabi-v7a -DANDROID_PLATFORM=android-26 -DCMAKE_BUILD_TYPE=Release \
    -DDECODERS_DIR="$build_root/install"
cmake --build "$build_root/native" --parallel "${CHROMA_BUILD_JOBS:-4}"
cp "$build_root/native/libwholphinchroma.so" "$output_dir/"
printf 'Chroma position library ready in %s\n' "$output_dir"
