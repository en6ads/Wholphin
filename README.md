# Wholphin FEL

Experimental fork of [Wholphin](https://github.com/damontecres/Wholphin), an
open-source Jellyfin client for Android TV. This fork adds native Dolby Vision
Profile 7 FEL and MEL playback on Fire TV Cube 3 using the Fire TV AV Magisk module.

Having trouble with playback? [Here’s what to include in a report](#troubleshooting).

## What’s new in v1.1.2-fel.7

- ExoPlayer supports the [optional 4K chroma corrections](#4k-chroma-settings) on Cube 3. Thanks to [en6ads](https://github.com/signde/firetv-passthrough/issues/11) for the research and test patterns.
- [h1srf](https://github.com/signde/Wholphin/pull/15) enabled Seerr integration in the Fire TV build. Open **Settings → More → Seerr integration** to connect, or use the login supplied by the Wholphin server plugin. Once connected, you can browse Discover and request movies and shows.

## 4K chroma settings

On a Cube 3 with [Fire TV AV v0.2.11 or later](https://github.com/signde/firetv-passthrough#4k-chroma-settings), open **Picture filters**, enable the options you want and reboot the Cube. Both are off by default.

- **Vertical chroma position** follows the placement specified in the video, including the enhancement layer during Dolby Vision FEL playback.
- **Bypass deinterlacing for 4K** preserves fine color detail in progressive SDR and HDR10. It also skips the deinterlacer’s noise reduction and deblocking. Dolby Vision already bypasses this stage.

These options apply to compatible, unencrypted 4K AVC and HEVC video. Playback continues normally if the module doesn’t provide the chroma helper.

## Changes in v1.1.2-fel.6

- An optional TrueHD packer helps prevent dropouts where scenes join on
  seamless branching discs. [See how to enable it](#truehd-seamless-branching).
- Wholphin corrects the playback clock for 96 and 192 kHz DTS-HD tracks and
  uses FFmpeg for FLAC to avoid losing precision in the Cube’s Android decoder.
- Music playback supports more lossless, high-resolution and multichannel
  tracks. **Play All** follows the same playback rules as individual songs.
- The Dolby Vision decoder waits for the display surface before starting.
  This fixes a [startup stall](https://github.com/signde/Wholphin/issues/7)
  that could leave a Profile 7 video spinning until the app retried with transcoding.
- The **Recommended** tabs in Movies and TV Shows leave more room for artwork
  and keep the title in place when the tabs disappear.

## Playback features

- Hardware Profile 7 FEL processing through ExoPlayer, with separate base-layer
  and enhancement-layer decoding. FEL and MEL keep their original Profile 7 metadata.
- HDMI audio reconnect handling during refresh-rate and Dolby Vision transitions,
  plus local FFmpeg audio decoding when needed.
- TrueHD and DTS-HD seek recovery on Cube 3, with fresh audio sessions to avoid
  stale playback counters and smaller DTS-HD buffers to prevent allocation failures.
- During full-screen ExoPlayer playback, press the remote’s three-line **Menu**
  button to see the display mode, decoder, audio output, buffer and memory use.
  Native Profile 7 playback also shows the enhancement layer and sampled Dolby
  Vision metadata. Press **Menu** again or **Back** to dismiss the overlay.
- Dolby Vision profile and FEL/MEL labels from Jellyfin metadata.
- Signde’s media icons appear in title details, Recommended rows, and library views
  with **Show details** enabled. Under **Settings → Advanced → Interface → Media icons**,
  choose **Color** (default), **Monochrome**, or **Text labels**. In color, Dolby
  Vision icons are green for P7 FEL, tangerine for P7 MEL, and white for other profiles. Monochrome also
  displays the rating star and Rotten Tomatoes icons in white.

FEL/MEL labels and their profile-specific icons require the optional
[HDR Metadata server plugin](https://github.com/signde/jellyfin-plugin-hdr-metadata).
The plugin is not required for FEL playback.

## Requirements

- Fire TV Cube 3 (Gazelle), rooted with Magisk and a compatible
  [Fire TV AV module](https://github.com/signde/firetv-passthrough/releases).
  Check your exact firmware build against the [supported firmware list](https://github.com/signde/firetv-passthrough#supported-firmware).
- A Dolby Vision-capable display. Lossless audio passthrough also requires a
  compatible HDMI audio system.
- Jellyfin server **12.4.0** used for testing. Other server versions have
  not been validated with this fork.

Native FEL support is for Cube 3 only. The Fire TV Stick 4K Max 2 is not supported
for this feature.

## Installation

1. Back up your app settings and server configuration.
2. Install the Fire TV AV module on supported firmware and reboot into Fire OS.
3. Sideload the **armeabi-v7a APK** from this fork’s
   [Releases](https://github.com/signde/Wholphin/releases). Store versions of
   Wholphin do not include these changes.
4. Open **Wholphin FEL**, connect to Jellyfin, and select **ExoPlayer** for playback.
   Enable audio passthrough and frame-rate matching as appropriate for your setup.
5. For FEL/MEL library labels, install the optional HDR Metadata plugin and refresh
   metadata for the titles you want labeled.

Wholphin FEL uses `com.github.damontecres.wholphin.fel` and can coexist with
stock Wholphin. Install a signed update over an earlier public release to keep
your settings. If you installed a debug build signed with a different key,
back up your settings before uninstalling it.

### Updates

Starting with v1.1.2-fel.5, Wholphin FEL checks this fork’s Cube releases,
including prereleases, when the app opens. Open **Settings** to review and
install an update or turn off automatic checks. Fire OS may ask you to allow
Wholphin FEL to install apps. If it returns you to Settings after you grant
permission, select **Download & Update** again. Separate S928X builds use
their own tags. On v1.1.2-fel.4 or earlier, sideload the signed APK once.

If **Install unknown apps** is empty on Fire OS 7.7.1.6, see the
[update workaround](#empty-install-unknown-apps-list-on-fire-os-7716).

## TrueHD seamless branching

Some Blu-ray remuxes have brief TrueHD dropouts where alternate scenes join.
If you hear them in ExoPlayer, try **Pack TrueHD in the app**. This option is
**off by default** and affects Wholphin FEL only.

1. Enable TrueHD passthrough on a compatible HDMI audio system.
2. In **Settings → Advanced Settings**, find **More** and turn on
   **Experimental settings**.
3. Open **Experimental settings**, turn on **Pack TrueHD in the app** and
   restart playback.

Wholphin packages the TrueHD stream for HDMI using Kodi’s approach. Atmos
metadata stays in the bitstream. If Fire OS refuses the IEC 61937 audio
track, Wholphin falls back to the system packer. Turn the option off to
return to the usual Fire OS behavior.

## Music and FLAC

Wholphin requests direct playback for supported music formats. When Jellyfin
needs to convert a song, Wholphin requests FLAC if the estimated bitrate
fits your limit, or AAC otherwise. The stereo downmix and AC-3 preferences
also apply. **Use AC3 for surround sound audio** leaves stereo songs alone.

On Cube 3, Wholphin uses FFmpeg for both 16-bit and 24-bit FLAC when available.
The built-in Android decoder discards the lowest eight bits of 24-bit samples.
For movies, selecting **Never use FFmpeg decoders** keeps the Android decoder.
The final PCM format depends on the audio output path and connected equipment.

## Troubleshooting

Pick one title that reliably shows the problem. Please include the following
when posting on XDA or [opening a playback issue](https://github.com/signde/Wholphin/issues/new?template=01-playback.yml).

- **Setup.** Device model, full OS build, Wholphin FEL version (including the
  `-fel` suffix), Jellyfin server version and any modules you use, with versions.
  List the TV, receiver or soundbar in HDMI connection order and mention whether
  you use Wi-Fi or Ethernet.
- **Steps to reproduce.** Include the player (ExoPlayer or MPV), selected audio
  and subtitle tracks, passthrough and frame-rate matching settings, and any
  experimental options. Give the playback timestamp and say whether it happens
  at the same spot on replay. For freezes, does audio continue? Does the buffer
  run out? If another player works, mention which one and what you changed.
- **Jellyfin dashboard.** While the problem is happening, check the active
  session for **Direct Play**, **Remux**, **Direct Stream** or **Transcoding**.
  Include any reasons Jellyfin lists and whether it converts audio or video.
- **Playback info.** In full-screen ExoPlayer, press **Menu** (☰) on the remote
  and take a photo of the overlay during the problem. For audio or HDR issues,
  also tell us what the receiver and TV report.
- **File details.** Attach the full [MediaInfo](https://mediaarea.net/en/MediaInfo)
  report in **Text** view for the original file. Keep the video, audio and
  subtitle sections, including any conformance errors.
- **Playback log.** Capture the same attempt using the steps below.

### Capture a playback log

In Wholphin FEL, open **Settings → Advanced Settings** and turn on **Verbose
logging** under **More**. Connect to the device with ADB. From a writable folder
on your **computer**, run this before pressing Play. If your prompt looks like
`gazelle:/ $` or `gazelle:/ #`, you’re already in the device shell. Run `exit`
to return to your computer first.

```sh
adb logcat -v threadtime -T 1 > wholphin-fel.txt
```

Reproduce the problem, wait about 10 seconds after it clears, then press
**Ctrl+C** in the terminal. If playback never recovers, stop the capture after
30 seconds. Note when the problem started. The log is in the folder where
you ran the command.

On Cube 3, run the first two commands while the title is still playing and
include the results. For Dolby Vision issues with Fire TV AV, also run the
last two commands. The last one requires root.

```sh
adb shell getprop ro.build.display.id
adb shell cat /sys/class/amhdmitx/amhdmitx0/hdmi_hdr_status
adb shell cat /sys/class/amhdmitx/amhdmitx0/dv_cap
adb shell su -c "cat /data/adb/modules/firetv_passthrough/video/fel-status.txt"
```

If ADB is unavailable, immediately after playback select **Send app logs to
current server** under **More** in **Advanced Settings**. Download the file
named on screen from **Jellyfin Dashboard → Logs**. This shorter log can miss
system and decoder messages.

Turn off **Verbose logging** when you finish. **Before posting**, review the
log, MediaInfo report and screenshots. Remove server URLs, IP addresses,
access tokens, API keys, usernames, private file paths and device identifiers.
Keep timestamps, codec details and error messages. Attach the redacted files
to your report.

### Empty Install unknown apps list on Fire OS 7.7.1.6

On Fire TV Cube 3, this bug affects **only Fire OS 7.7.1.6** (`PS7716.5665N`).
Fire OS may block the update and then report that no apps have requested
permission to install other apps. Amazon fixed this in 7.7.1.7.

Connect to the Cube with ADB. Run this command once from a terminal on your
**computer** to grant installation permission only to Wholphin FEL.

```sh
adb shell appops set com.github.damontecres.wholphin.fel REQUEST_INSTALL_PACKAGES allow
```

In Wholphin FEL, go to **Settings → Install update → Download & Update**.
Select **Install** when Fire OS prompts you.

## Limitations

- Experimental. Back up first and use at your own risk. If it breaks, you keep
  both pieces.
- Native Profile 7 playback requires unencrypted content and an active FEL module.
  MPV does not use this fork’s FEL integration.
- 4K60 FEL performance has not been validated. Start with normal movie frame rates.
- Jellyfin may still transcode unsupported media. Check its playback information
  if a title does not direct play.
- TrueHD sample-rate support depends on the connected audio system. Local PCM
  decoding does not preserve Atmos objects.
- Files with missing or conflicting FEL/MEL metadata use the generic Dolby Vision
  icon. The plugin cannot label remote streams or files with multiple video tracks.

## Credits and development

Thanks to [damontecres and the Wholphin contributors](https://github.com/damontecres/Wholphin)
for the client, and [djnice](https://github.com/djnice/vlc-fel-android) for the
Android FEL work adapted for Cube 3. This fork also uses quietvoid’s libdovi and
Media3’s FFmpeg audio extension. The media-flag artwork is from signde’s Kodi addon.

Thanks to [en6ads](https://github.com/en6ads) for the TrueHD packer, music
playback improvements, DTS-HD timing correction and FLAC decoder selection.
The packer builds on work by Team Kodi, [SamuriHL](https://github.com/xbmc/xbmc/pull/28541)
and Hendrik Leppkes (LAV Filters). Thanks to dav-hofmann for helping diagnose
and test the Dolby Vision startup fix.

See [native/README.md](native/README.md) for the playback implementation, dependency
licenses, build instructions, and tests.
