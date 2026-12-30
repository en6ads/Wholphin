# 4K chroma corrections

**Wholphin FEL v1.1.2-fel.7 or later · Fire TV AV v0.2.11 or later**

Use ExoPlayer on a Cube 3 with the FEL helper enabled, even for SDR and HDR10. In **Fire TV AV → Picture filters**, choose the options you want and reboot the Cube. Both options default to off.

- **Vertical chroma position** follows the placement specified in the video, including the enhancement layer during Dolby Vision FEL playback.
- **Bypass deinterlacing for 4K** preserves fine color detail in progressive SDR and HDR10. It also skips the deinterlacer’s noise reduction and deblocking. Dolby Vision already bypasses this stage.

Turning **Bypass deinterlacing for 4K** on enables the bypass. Leaving it off keeps normal Fire OS processing.

## Which videos qualify?

The corrections apply to unencrypted, progressive 4K 4:2:0 AVC and HEVC streams. They leave 1080p and interlaced video alone. If the module lacks the chroma helper, playback continues normally.

See the [Fire TV AV chroma guide](https://signde.github.io/firetv-passthrough/video/chroma/) for firmware requirements and supported players.
