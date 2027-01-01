# PGS subtitles

**Requires Wholphin FEL v1.1.2-fel.8 or later.**

The player handles both improvements independently of Fire TV AV. Neither change requires PS7718.5826N.

Blu-ray PGS subtitles are images. In ExoPlayer, enable **Direct play PGS subtitles** so the Cube draws them. If Jellyfin burns subtitles into the video, the player receives a picture with the subtitles already in it.

## Colors and brightness

Wholphin corrects the PGS palette automatically. This addresses dim whites, raised blacks and color shifts. HDR10 and Dolby Vision movies can carry either HDR or ordinary subtitle palettes. The player checks the palette when deciding how to display it.

## Sharper image subtitles

On Cube 3, the normal app layer is 1080p even when HDMI output is 4K. If you see jagged outlines, try **Sharper image subtitles** in [Wholphin FEL settings](../start/settings.md#wholphin-fel-settings). It defaults to off.

Check the output resolution in the [playback overlay](../interface.md#playback-overlay). A 4K file playing at 1080p still uses the normal subtitle view.

With 4K output, the player draws a separate layer over the subtitle area to preserve fine detail. If that layer is unavailable, Wholphin uses the usual subtitle view. Text formats such as SRT are unaffected.

To compare, replay the same subtitle with the option off and on. Check fine outlines and letters against the same background.
