# Blu-ray 3D (MVC) playback on Fire TV Cube 3

Plays Blu-ray 3D MKVs (H.264 MVC, as MakeMKV writes them) in 3D with HDMI 1.4 frame packing, through the Cube's
hardware MVC decoder. It requires the Fire TV AV Magisk module with its MVC 3D helper and shared
`/dev/mvc3dhw` interface (see its `docs/MVC3D-INTERFACE.md`). No module, root grant or system file is used by the
player itself, and nothing is installed by it.

ExoPlayer keeps demuxing, audio, its clock, seeking and subtitles. For an MVC track the video renderer gets
`Mvc3dCodecAdapter` instead of a MediaCodec: access units go to this library, which feeds the hardware MVC decoder
(`amvdec_h264mvc` through `/dev/amstream_vbuf`, with the frame_num rewrite) and shows each decoded picture through
the helper at the time ExoPlayer released it. The helper switches HDMI to 1080p24 frame packed when the session
starts and puts the display back when it ends. Other streams keep Wholphin's normal playback path, and so does
everything when the experimental setting is off, the helper is missing, or this app may not open its device.

## Credits

`libmvc3dplay/` is the hardware path of djnice's libmvc3dplay (`include/mvc3dplay.h`, `include/mvcfnr.h`,
`src/mvc3dhw.c`, `src/mvcfnr.c`) from https://github.com/djnice/vlc-fel-android commit
`8350afb8ca301a1771061643ce758b5ee846e97c`, with one addition: `mvc3d_hw_open_flags()` / `mvc3d_hw_start_flags()`
(MVC3D_HW_START flags in and out; `mvc3d_hw_open()` is unchanged and asks for none). It is GPL-2.0-or-later; its
license is in `libmvc3dplay/LICENSE`.
`include/mvc3d_uapi.h` is the helper's interface (the same ABI as djnice's S905X4 module).

`mvc3d_player.c` (decode and output threads, the picture timing) and the JNI bridge `wholphinmvc3d.c` are this
fork's.

## Development build

Set `ANDROID_NDK_HOME` to NDK r28c and run:

```sh
./scripts/build-firetv-mvc3d.sh
./gradlew :app:assembleFiretvDebug
```

The native build produces a gitignored `libwholphinmvc3d.so` for the Cube's 32-bit Android userspace. Builds
without it use upstream playback behaviour. A release needs it: `./gradlew :app:assembleFiretvRelease` fails if
the ARMv7 APKs lack it (see `native/README.md`, Release build).
