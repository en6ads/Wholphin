cmake_minimum_required(VERSION 3.18)
project(wholphinchroma LANGUAGES C)
# FFmpeg with nothing but its HEVC decoder, and dav1d for AV1, both built by scripts/build-firetv-chroma.sh
set(DECODERS_DIR "" CACHE PATH "Install prefix of FFmpeg and dav1d")
add_library(wholphinchroma SHARED wholphinchroma.c chroma_height.c)
target_compile_features(wholphinchroma PRIVATE c_std_11)
target_compile_options(wholphinchroma PRIVATE -O3 -Wall -Wextra -fvisibility=hidden)
target_include_directories(wholphinchroma PRIVATE "${DECODERS_DIR}/include")
target_link_libraries(wholphinchroma PRIVATE "${DECODERS_DIR}/lib/libavcodec.a" "${DECODERS_DIR}/lib/libavutil.a"
    "${DECODERS_DIR}/lib/libdav1d.a" m)
target_link_options(wholphinchroma PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -Wl,-z,max-page-size=16384)
