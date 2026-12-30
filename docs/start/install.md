# Install Wholphin FEL

These instructions cover the Fire TV Cube (3rd gen, **Gazelle**). The Cube build can coexist with stock Wholphin. It uses the package ID `com.github.damontecres.wholphin.fel`.

## Before installing

- Check the **FEL** column for your exact Fire OS build in the [Fire TV AV firmware table](https://signde.github.io/firetv-passthrough/start/firmware/#cube-3-gazelle). The Cube needs root and Magisk. The Fire TV Stick 4K Max 2 lacks native FEL support.
- For Dolby Vision, check that the TV and any receiver, switch or soundbar between the Cube and TV support Dolby Vision. For lossless audio, check the [HDMI audio requirements](../audio/passthrough.md).
- Have your Jellyfin server address and sign-in ready. We tested this fork with Jellyfin **12.4.0**. Other server versions remain unverified.

## Install the module and player

1. Back up your app settings and server configuration.
2. Install the [Fire TV AV main module](https://github.com/signde/firetv-passthrough/releases) through Magisk and reboot into Fire OS. The optional Zygisk companion is unnecessary for FEL. See the [module installation guide](https://signde.github.io/firetv-passthrough/start/install/).
3. Download the signed **armeabi-v7a** APK from [Wholphin FEL releases](https://github.com/signde/Wholphin/releases). Choose a Cube tag such as `v1.1.2-fel.8`. Tags containing `S928X` target other hardware.
4. Sideload the APK. If you already use ADB, run `adb install -r` followed by the APK filename on your computer.
5. Open **Wholphin FEL** and connect to Jellyfin. Select **ExoPlayer** under [Playback Backend](settings.md).

The store version of Wholphin lacks this fork’s playback changes. Check for the **FEL** label on the app tile if both versions are installed.

## First playback

Start an unencrypted Profile 7 movie. Check for **Direct Play** in the Jellyfin dashboard and press **Menu** on the remote to inspect the decoder. Follow [Verify FEL playback](../video/fel.md#verify-playback) to check the enhancement layer.

For library labels, install the optional [HDR Metadata plugin](../interface.md#media-icons). You can skip that step for playback.
