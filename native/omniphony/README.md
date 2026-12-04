# Spatial audio on headphones (Omniphony) on Fire TV Cube 3

Renders a film's sound for headphones with [Omniphony](https://github.com/mgth/Omniphony)'s binaural engine: Atmos
(TrueHD and E-AC-3 JOC) and DTS:X objects and Auro-3D heights by their position, everything else by its channel
layout. It is an experimental setting (Advanced Settings → Experimental settings → Spatial audio), on only while
wired, USB or Bluetooth headphones are connected. HDMI keeps passthrough and the FFmpeg decoders as before. Builds
without the libraries, and every session with the setting off, keep Wholphin's normal audio path.

The settings and the tuning around them follow CoreELEC p3i T5's Kodi integration
([pannal/CoreELEC](https://github.com/pannal/CoreELEC/releases/tag/T5), `DVDAudioCodecOmniphony` in pannal/xbmc),
so a setting sounds the same on both: the same ranges, steps and defaults, the same room presets and level
matching, the same fixed parameters. The head models other than the built-in HRTF are Omniphony's own HRIR sets.

There are two paths, as in T5:

- **Objects** (`OmniphonyAudioRenderer`, a Media3 `DecoderAudioRenderer`): TrueHD, E-AC-3 and DTS go to the engine
  undecoded. harletty's bridges decode them inside the engine, which renders objects by position. The renderer
  outputs stereo float. (T5's cascade mode, objects onto 12 virtual speakers first, is left out: the Cube renders
  objects directly in real time with room to spare.)
- **PCM** (`OmniphonyPcmSink`, a `ForwardingAudioSink`): audio the player decodes itself (AC-3, AAC, FLAC, the
  object formats with object-based rendering off) goes to the engine as channels through Omniphony's PCM bridge. It wraps
  the sink because Media3 runs `AudioProcessor`s only on 16-bit PCM when float output is on, as it is on the Cube.

The engine runs in real time on the Cube's ARMv7 userspace on one thread. On a TrueHD Atmos sample with 11 objects
(T5's settings, built-in HRTF, medium room) it rendered at 2.2 to 2.5 times real time, and DTS-HD MA at 5.7 times.

Not included: T5's custom HRTF (SOFA) and measured room (BRIR) files, and its user config file override.

## Credits and licenses

- **Omniphony** (`liborender.so`, `libpcm_bridge.so`): https://github.com/mgth/Omniphony, as forked for CoreELEC
  T5 by https://github.com/v-lix/Omniphony, commit `c155c5e6914a7e4a99e27d37930891b8ab250c76`. GPL-3.0-or-later.
- **harletty-bridge** (`libharletty_dolby_bridge.so`, `libharletty_dts_bridge.so`):
  https://github.com/harletty/harletty-bridge, as forked for T5 by https://github.com/v-lix/harletty-bridge, commit
  `434420c0e2bd31d1bd230305fa21513b6ea35c78`. The bridges are GPL-3.0-or-later; the decoder crates they build in
  are Apache-2.0 or LGPL-2.1-or-later (see its `LICENSES/`).
- CoreELEC p3i T5 (pannal) for the settings, the tuning and the routing between the two paths.

`omniphony_jni.c` (the JNI bridge) and the Kotlin side (`util/omniphony`) are this fork's. The JNI bridge links
`liborender` and is GPL-3.0-or-later.

Wholphin is GPL-2.0. These libraries are GPL-3.0-or-later and are not in the repository: the build script fetches
and builds them, and an APK that packages them is a combined work under GPL-3.0's terms.

## Development build

Needs Rust with the `armv7-linux-androideabi` target, Git and NDK r28c or later:

```sh
rustup target add armv7-linux-androideabi
export ANDROID_NDK_HOME=/path/to/android-ndk-r28c
./scripts/build-firetv-omniphony.sh
./gradlew :app:assembleFiretvDebug
```

The script checks out the two pinned commits (into `.build/firetv-omniphony`, or `OMNIPHONY_BUILD_ROOT`), builds the
engine and the three bridges, and builds the JNI bridge against them. Its output goes to the gitignored
`app/src/main/jniLibs/armeabi-v7a`. With `liborender.so` there, the app installs its native libraries extracted
(`useLegacyPackaging`), because the engine opens the bridges as files in the native library folder.

The settings' config is unit tested:

```sh
./gradlew :app:testFiretvDebugUnitTest --tests '*OmniphonySettingsTest'
```

On the device, `adb logcat | grep -i omniphony` shows the engine's version, each session's path (objects or PCM),
its source and object count, and its latency.
