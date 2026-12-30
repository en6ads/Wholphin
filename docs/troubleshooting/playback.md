# Playback problems

Pick a title you can replay at the same timestamp. Change one setting or track at a time. Check the [playback overlay](../interface.md#playback-overlay) and the Jellyfin dashboard after each change.

## Jellyfin transcodes the video

Read the reason in the active dashboard session. If it mentions bitrate, check the client limit and whether Jellyfin treats the connection as remote. A server-side remote bitrate limit can apply even on your home network. If subtitles are being burned in, replay the same section with subtitles off. Video transcoding removes the enhancement layer.

## HDR10 instead of Dolby Vision

Check the source profile, the Cube’s exact firmware and the [FEL helper status](https://signde.github.io/firetv-passthrough/help/#check-module-status). Make sure the receiver or switch reports Dolby Vision support to the Cube. Use ExoPlayer and try a [known FEL pattern](../video/fel.md#verify-playback).

If the TV shows Dolby Vision but the library icon is generic, check the [server plugin and metadata](../interface.md#media-icons).

## Picture freezes while the audio continues

Replay the same section with a stereo or AC-3 track. If that clears the freeze, include both track formats and the receiver’s reported input format in your report. For DTS-HD sources, mention whether the receiver reports DTS core or DTS-HD. Capture a log with the failing track selected.

## Sound drops out or playback won’t start

- For short TrueHD cuts at the same scene changes, try [Pack TrueHD in the app](../audio/truehd.md).
- If playback fails after switching from Kodi, force-stop Kodi and reopen the title in Wholphin FEL. An audio session can remain open after leaving Kodi. Mention whether closing it changed the result.
- For PCM or missing surround channels, follow the [HDMI audio checks](../audio/passthrough.md).

## Subtitles look wrong

Check whether Jellyfin is burning subtitles into the video. For PGS tracks drawn by the player, see [colors and sharpness](../video/subtitles.md). If only subtitles in the black bars disappear during Dolby Vision, check [level 5 settings](../video/levels.md).

[Report a playback issue :material-arrow-right:](index.md){ .md-button .md-button--primary }
