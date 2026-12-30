# VC-1 and Blu-ray 3D

These features use separate Fire TV AV options on Cube 3 firmware **PS7718.5826N**. Leave both off for ordinary AVC, HEVC and Dolby Vision movies.

## VC-1 hardware decoding

**Requires Wholphin FEL v1.1.2-fel.8 or later and Fire TV AV v0.3.0 or later.**

1. In **Fire TV AV**, turn on **Enable VC-1 decoder** and reboot the Cube.
2. Open Wholphin FEL and play a VC-1 title up to 1080p in ExoPlayer.
3. Check the Jellyfin dashboard for video transcoding. Press **Menu** during playback to check which decoder is active.

Wholphin reports VC-1 support to Jellyfin when the decoder is available. It reads the frame rate from the video and corrects MKV picture timestamps when the file supplies decode times in place of display times. Files that already supply display times keep them.

[Fire TV AV VC-1 guide](https://signde.github.io/firetv-passthrough/video/vc1/)

## Blu-ray 3D

**Experimental and community supported.** Use an MVC MKV and a display that accepts HDMI 3D frame packing. Any receiver or switch in the chain must pass the 3D signal.

1. Enable **Blu-ray 3D (MVC)** in Fire TV AV. Check that the app reports the helper as running.
2. In Wholphin FEL, open [Experimental settings](../start/settings.md#experimental-settings) and enable **Blu-ray 3D (MVC) frame packing**.
3. Direct Play the MVC file in ExoPlayer and check that the display enters 3D mode.

[Fire TV AV Blu-ray 3D guide](https://signde.github.io/firetv-passthrough/video/mvc/)
