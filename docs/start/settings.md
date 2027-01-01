# Recommended settings

For a first test, select **ExoPlayer** and play a known file before enabling any experimental options. Open **Settings → More → Advanced Settings** in Wholphin FEL.

| Section | Setting | Starting point |
| --- | --- | --- |
| Playback Backend | Playback Backend | Choose **ExoPlayer** for native Profile 7. MPV uses a different playback path. |
| Playback Backend | Always downmix to stereo | Leave off for surround audio. |
| Playback Backend | Direct play PGS subtitles | Leave on so the player can draw Blu-ray subtitles locally. |
| Playback | Refresh rate switching | Turn on if the TV and receiver accept the movie’s frame rate. Expect a brief blank screen during a mode change. |
| Interface | Media icons | Keep **Color** for distinct FEL and MEL labels. |

Keep **Convert Dolby Vision Profile 7 to 8.1** off for native FEL. Conversion produces a single-layer stream. Leave compatibility overrides alone while checking whether Jellyfin offers Direct Play.

## Wholphin FEL settings

On Cube 3, **Settings → More → Wholphin FEL settings** holds the options made for that device. All default to off. Enable only the feature you want to test.

- [Pack TrueHD in the app](../audio/truehd.md) can help with brief audio cuts at scene joins.
- [Sharper image subtitles](../video/subtitles.md) draws PGS subtitles at 4K on compatible builds.
- [Measure 4K color position](../video/chroma.md#films-with-the-wrong-position-in-the-file) corrects 4K films whose file gives the wrong one, on compatible builds.
- [Blu-ray 3D (MVC) frame packing](../video/bluray.md#blu-ray-3d) requires a 3D display and the corresponding module helper.

Up to v1.1.2-fel.8 these options were in **Experimental settings**. If that was turned off, they stay off after the update.

## Experimental settings

In **Advanced Settings**, scroll to **More**, turn on **Experimental settings**, then open that section. Enable only the feature you want to test.

## Settings in Fire TV AV

For [4K chroma corrections](../video/chroma.md), use **Picture filters** in the separate **Fire TV AV** app. These options work with Wholphin FEL v1.1.2-fel.7 and Fire TV AV v0.2.11 or later.

On **PS7718.5826N**, Fire TV AV **v0.3.0** adds the following options. All default to off.

| Fire TV AV setting | What changes | Wholphin requirement |
| --- | --- | --- |
| [Full HDR10 bit depth](https://signde.github.io/firetv-passthrough/video/hdr10/) | Preserves 10-bit gradients in HDR10 and HLG on compatible HDMI connections. | Works with existing player builds. |
| [Correct Dolby Vision brightness](https://signde.github.io/firetv-passthrough/video/brightness/) | Corrects dark shades in display-led Dolby Vision. | Works with existing player builds. |
| [Restore DV levels](../video/levels.md) | Restores film metadata for display-led Dolby Vision. | Wholphin FEL v1.1.2-fel.8 and later can also report when menus and subtitles appear. |
| [Enable VC-1 decoder](../video/bluray.md) | Exposes the hardware decoder after a reboot. | Use v1.1.2-fel.8 or later for Jellyfin detection and MKV timing fixes. |
