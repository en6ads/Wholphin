#!/usr/bin/env bash
set -euo pipefail

# Build the optional, ARMv7-only Fire TV Cube 3 Blu-ray 3D (MVC) JNI library from source.
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}"
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
build_dir="$repo_dir/native/mvc3d/build/armeabi-v7a"
output_dir="$repo_dir/app/src/main/jniLibs/armeabi-v7a"
cmake -S "$repo_dir/native/mvc3d" -B "$build_dir" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=armeabi-v7a -DANDROID_PLATFORM=android-26 \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo
cmake --build "$build_dir" --parallel "${MVC3D_BUILD_JOBS:-4}"
mkdir -p "$output_dir"
cp "$build_dir/libwholphinmvc3d.so" "$output_dir/"
# The normal Gradle build packages this generated library. It is gitignored.
printf '%s\n' 'Native MVC 3D library ready. Build with ./gradlew :app:assembleFiretvDebug'
