# Dolby Vision levels

**Fire TV AV v0.3.0 or later · Cube 3 · PS7718.5826N**

The module restores film metadata with any player. For automatic menu and subtitle detection, use **Wholphin FEL v1.1.2-fel.8 or later** and leave the Fire TV AV FEL helper enabled.

Some TVs use Dolby Vision level 5 metadata to blank the black bars above and below a movie. That can hide menus or subtitles drawn there. Wholphin tells Fire TV AV when these overlays appear and disappear.

## Keep menus and subtitles visible

1. For display-led Dolby Vision, open **Fire TV AV** and enable **Restore DV levels**. This feature defaults to off and takes effect immediately.
2. Leave **Level 5 (black bars)**, **Clear level 5 for menus** and **Clear level 5 for subtitles** enabled.
3. Play a letterboxed movie in ExoPlayer. Open and close the controls, then check a subtitle that extends into a black bar.

Fire TV AV temporarily clears level 5 while the selected overlay is visible. When it disappears, the module can send the film’s values again. The TV decides how to use them.

With older player builds, level 5 stays at zero while either clearing option is on. If the module interface is absent, Wholphin skips the notifications and playback continues normally. See [Restore Dolby Vision levels](https://signde.github.io/firetv-passthrough/video/levels/) for the full list of metadata options.
