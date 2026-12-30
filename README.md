# Wholphin FEL

Wholphin FEL is an experimental fork of [Wholphin](https://github.com/damontecres/Wholphin), an open-source Jellyfin client for Android TV. It adds hardware Dolby Vision Profile 7 FEL and MEL playback on a rooted **Fire TV Cube (3rd gen, Gazelle)** with [Fire TV AV](https://github.com/signde/firetv-passthrough).

[Downloads](https://github.com/signde/Wholphin/releases) · [Documentation](https://signde.github.io/Wholphin/) · [Installation](#installation) · [Updates](#updates) · [Troubleshooting](https://signde.github.io/Wholphin/troubleshooting/) · [Changelog](CHANGELOG.md) · [Discuss on XDA](https://xdaforums.com/t/mod-magisk-root-fireos-7-8-fire-tv-av-audio-passthrough-dolby-vision-fel.4804107/)

**Use at your own risk. If it breaks, you keep both pieces.**

## Playback features

| Feature | What you get |
| --- | --- |
| [Dolby Vision Profile 7](https://signde.github.io/Wholphin/video/fel/) | ExoPlayer decodes both layers of FEL in hardware. FEL and MEL retain the original Dolby Vision metadata. |
| [HDMI audio](https://signde.github.io/Wholphin/audio/passthrough/) | TrueHD and DTS-HD seek recovery, audio reconnection after display changes and local FFmpeg decoding when needed. |
| [Playback information](https://signde.github.io/Wholphin/interface/) | Press **Menu** during playback to see the decoder, enhancement layer, display mode, audio output and buffer. |
| [Library labels](https://signde.github.io/Wholphin/interface/#media-icons) | Identify FEL and MEL titles with the optional [HDR Metadata plugin](https://github.com/signde/jellyfin-plugin-hdr-metadata). Playback works without the plugin. |

## Requirements

- A rooted Cube 3 with Magisk and a [firmware build that supports FEL](https://signde.github.io/firetv-passthrough/start/firmware/#cube-3-gazelle).
- A Dolby Vision display and an HDMI chain that passes Dolby Vision to it. Lossless passthrough requires a compatible receiver or soundbar.
- A Jellyfin server. We tested with **12.4.0**.

## Installation

1. Back up your settings. Install the [Fire TV AV main module](https://github.com/signde/firetv-passthrough/releases) and reboot the Cube.
2. Sideload the signed **armeabi-v7a** APK from a [Cube release](https://github.com/signde/Wholphin/releases) tagged `-fel` or `-fel.N`. You can keep stock Wholphin installed alongside it.
3. Open **Wholphin FEL**, connect to Jellyfin and select **ExoPlayer**. Start a Profile 7 title and check for **Direct Play** in the Jellyfin dashboard.

[Installation guide](https://signde.github.io/Wholphin/start/install/) · [Recommended settings](https://signde.github.io/Wholphin/start/settings/) · [Verify FEL playback](https://signde.github.io/Wholphin/video/fel/#verify-playback)

### Updates

Since v1.1.2-fel.5, Wholphin FEL checks for Cube releases, including prereleases, when you open the app. Go to **Settings** to install an update or disable automatic checks. On earlier versions, [sideload a signed update](https://signde.github.io/Wholphin/start/updates/) once.

## 4K chroma settings

[Two optional Fire TV AV settings](https://signde.github.io/Wholphin/video/chroma/) correct vertical color placement and preserve fine color detail in compatible 4K video. Both default to off.

## TrueHD seamless branching

If audio drops out where scenes join, try [Pack TrueHD in the app](https://signde.github.io/Wholphin/audio/truehd/). It defaults to off and preserves Atmos metadata.

## Music and FLAC

Wholphin requests direct playback for supported songs and uses FFmpeg for [16-bit and 24-bit FLAC](https://signde.github.io/Wholphin/audio/music/) on Cube 3 when available.

## Troubleshooting

[Start with the playback checklist](https://signde.github.io/Wholphin/troubleshooting/). Include the Jellyfin playback decision, a photo of the **Menu** overlay, MediaInfo and a redacted log from the same attempt.

<a name="capture-a-playback-log"></a>
<a name="empty-install-unknown-apps-list-on-fire-os-7716"></a>

[Capture a playback log](https://signde.github.io/Wholphin/troubleshooting/#capture-a-playback-log) · [Fire OS 7.7.1.6 update workaround](https://signde.github.io/Wholphin/troubleshooting/updates/)

## Limitations

Native FEL requires unencrypted video and ExoPlayer on Cube 3. MPV and the Fire TV Stick 4K Max 2 lack this integration. We haven’t validated 4K60 FEL. See [common playback problems](https://signde.github.io/Wholphin/troubleshooting/playback/).

## Credits and development

Thanks to [damontecres and the Wholphin contributors](https://github.com/damontecres/Wholphin), [djnice](https://github.com/djnice/vlc-fel-android), [en6ads](https://github.com/en6ads), h1srf and dav-hofmann. See the [credits](https://signde.github.io/Wholphin/development/#credits) and [native build guide](native/README.md) for dependencies, licenses and tests.

[Contributing](CONTRIBUTING.md) · [GPLv2](LICENSE) · [Media artwork license](MEDIA_FLAGS_LICENSE.txt)

<a name="whats-new-in-v112-fel7"></a>
<a name="changes-in-v112-fel6"></a>

[Release notes for v1.1.2-fel.8 and earlier builds](CHANGELOG.md)
