#!/usr/bin/env bash
set -euo pipefail

# Build the optional Omniphony spatial audio libraries for the Fire TV Cube 3's ARMv7 userspace: Omniphony's engine
# (liborender), the decoder bridges it loads (harletty's Dolby and DTS bridges for the formats with objects or heights,
# Omniphony's PCM bridge for audio the player decodes itself), and the JNI glue (native/omniphony). Output goes to the
# gitignored app/src/main/jniLibs/armeabi-v7a; without it the app has no Omniphony.
#
# The pins are the ones CoreELEC p3i T5 ships (pannal/CoreELEC, packages/multimedia/omniphony and harletty-bridge):
# v-lix's forks, which add the PCM bridge, the decode thread, drain, the decoded sample rate, custom HRTF and measured
# room (BRIR) support and the strict config check to upstream (mgth/Omniphony, harletty/harletty-bridge). Both build
# against the fork's bridge_api 0.7: a bridge loads only in an engine of its own minor version.
#
# Needs Rust with the armv7-linux-androideabi target (rustup target add armv7-linux-androideabi), Git, and the NDK.
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK (r28c or later)}"
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
build_root="${OMNIPHONY_BUILD_ROOT:-$repo_dir/.build/firetv-omniphony}"
output_dir="$repo_dir/app/src/main/jniLibs/armeabi-v7a"
api=26
target=armv7-linux-androideabi

omniphony_url=https://github.com/v-lix/Omniphony.git
omniphony_rev=c155c5e6914a7e4a99e27d37930891b8ab250c76
harletty_url=https://github.com/v-lix/harletty-bridge.git
harletty_rev=434420c0e2bd31d1bd230305fa21513b6ea35c78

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

checkout() { # url rev dir
    if [ ! -d "$3/.git" ]; then
        git init -q "$3"
        git -C "$3" remote add origin "$1"
    fi
    if [ "$(git -C "$3" rev-parse -q --verify HEAD || true)" != "$2" ]; then
        git -C "$3" fetch -q --depth 1 origin "$2"
        git -C "$3" checkout -q --detach FETCH_HEAD
    fi
    [ "$(git -C "$3" rev-parse HEAD)" = "$2" ]
}

# The bridges reach Omniphony's bridge_api as a sibling checkout named Omniphony (bridge/../../Omniphony).
mkdir -p "$build_root"
checkout "$omniphony_url" "$omniphony_rev" "$build_root/Omniphony"
checkout "$harletty_url" "$harletty_rev" "$build_root/harletty-bridge"

export CARGO_TARGET_DIR="$build_root/target"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$clang"
export CC_armv7_linux_androideabi="$clang"
export CXX_armv7_linux_androideabi="$bin/armv7a-linux-androideabi$api-clang++$cmd"
export AR_armv7_linux_androideabi="$bin/llvm-ar"
(cd "$build_root/Omniphony/omniphony-renderer" &&
    cargo build --release --locked -p orender_ffi -p pcm_bridge --target $target)
(cd "$build_root/harletty-bridge" &&
    HARLETTY_OMNIPHONY_COMMIT=$omniphony_rev \
        cargo build --release --locked -p harletty-dolby-bridge -p harletty-dts-bridge --target $target)

built="$CARGO_TARGET_DIR/$target/release"
mkdir -p "$output_dir"
for lib in liborender.so libpcm_bridge.so libharletty_dolby_bridge.so libharletty_dts_bridge.so; do
    "$strip" --strip-unneeded -o "$output_dir/$lib" "$built/$lib"
done
# The glue links liborender as it is packaged; the engine loads the bridges itself (ORENDER_BRIDGE_DIR).
"$clang" -shared -fPIC -O2 -Wall -Wextra -Werror -o "$output_dir/libwholphinomniphony.so" \
    "$repo_dir/native/omniphony/omniphony_jni.c" -L"$output_dir" -lorender \
    -Wl,-soname,libwholphinomniphony.so
"$strip" --strip-unneeded "$output_dir/libwholphinomniphony.so"
ls -l "$output_dir"/liborender.so "$output_dir"/lib*_bridge.so "$output_dir"/libwholphinomniphony.so
printf '%s\n' 'Omniphony libraries ready. Build with ./gradlew :app:assembleFiretvDebug'
