# Wholphin FEL changelog

This history covers the Cube 3 fork. See [GitHub Releases](https://github.com/signde/Wholphin/releases) for APKs and earlier builds.

## v1.1.2-fel.8

Thanks to [en6ads](https://github.com/en6ads) for these playback changes.

- [Dolby Vision levels](docs/video/levels.md). Wholphin tells Fire TV AV when menus and subtitles appear so the display can show them in the black bars. [#16](https://github.com/signde/Wholphin/pull/16)
- [VC-1](docs/video/bluray.md). Wholphin reports the available hardware decoder to Jellyfin, reads the frame rate from the video and corrects display times in MKV files when needed. [#17](https://github.com/signde/Wholphin/pull/17)
- [PGS subtitles](docs/video/subtitles.md). ExoPlayer corrects subtitle colors and brightness on SDR and HDR titles. The optional **Sharper image subtitles** setting renders PGS at 4K on Cube 3. [#18](https://github.com/signde/Wholphin/pull/18) and [#19](https://github.com/signde/Wholphin/pull/19)

The new [playback checklist](docs/troubleshooting/index.md) covers logs, MediaInfo and the Jellyfin dashboard. See also the [Fire OS 7.7.1.6 update workaround](docs/troubleshooting/updates.md).

## v1.1.2-fel.7

- ExoPlayer supports the [optional 4K chroma corrections](docs/video/chroma.md) on Cube 3. Thanks to [en6ads](https://github.com/signde/firetv-passthrough/issues/11) for the research and test patterns.
- [h1srf](https://github.com/signde/Wholphin/pull/15) enabled Seerr integration in the Fire TV build. Open **Settings → More → Seerr integration** to connect, or use the login supplied by the Wholphin server plugin. Once connected, you can browse Discover and request movies and shows.

## v1.1.2-fel.6

- An optional TrueHD packer helps prevent dropouts where scenes join on
  seamless branching discs. [See how to enable it](docs/audio/truehd.md).
- Wholphin corrects the playback clock for 96 and 192 kHz DTS-HD tracks and
  uses FFmpeg for FLAC to avoid losing precision in the Cube’s Android decoder.
- Music playback supports more lossless, high-resolution and multichannel
  tracks. **Play All** follows the same playback rules as individual songs.
- The Dolby Vision decoder waits for the display surface before starting.
  This fixes a [startup stall](https://github.com/signde/Wholphin/issues/7)
  that could leave a Profile 7 video spinning until the app retried with transcoding.
- The **Recommended** tabs in Movies and TV Shows leave more room for artwork
  and keep the title in place when the tabs disappear.
