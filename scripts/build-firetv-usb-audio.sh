#!/usr/bin/env bash
set -euo pipefail

# Build the optional direct USB output engine (native/usb-audio/usb_audio_jni.c) for the Fire TV Cube 3's ARMv7
# userspace: it streams PCM to a USB Audio Class DAC through usbfs, past Android's mixer, volume and resampler
# (util/usb/UsbDirect). Output goes to the gitignored app/src/main/jniLibs/armeabi-v7a; without it the app plays
# through Android's audio as before.
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK (r28c or later)}"
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
output_dir="$repo_dir/app/src/main/jniLibs/armeabi-v7a"
api=26
case "$(uname -s)" in
    Linux*) host=linux-x86_64; cmd= ;;
    Darwin*) host=darwin-x86_64; cmd= ;;
    MINGW* | MSYS* | CYGWIN*) host=windows-x86_64; cmd=.cmd ;;
    *) echo "Unsupported host $(uname -s)" >&2; exit 1 ;;
esac
bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
clang="$bin/armv7a-linux-androideabi$api-clang$cmd"
strip="$bin/llvm-strip"
[ -x "$strip" ] || strip="$strip.exe"

mkdir -p "$output_dir"
"$clang" -shared -fPIC -O2 -Wall -Wextra -Werror -Wno-gnu-variable-sized-type-not-at-end \
    -o "$output_dir/libusb_audio_jni.so" "$repo_dir/native/usb-audio/usb_audio_jni.c" -llog -lm \
    -Wl,-soname,libusb_audio_jni.so
"$strip" --strip-unneeded "$output_dir/libusb_audio_jni.so"
ls -l "$output_dir/libusb_audio_jni.so"
