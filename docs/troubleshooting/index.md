# Report a playback issue

Pick one title that reliably shows the problem. Please include the following
when posting on [XDA](https://xdaforums.com/t/mod-magisk-root-fireos-7-8-fire-tv-av-audio-passthrough-dolby-vision-fel.4804107/) or [opening a playback issue](https://github.com/signde/Wholphin/issues/new?template=01-playback.yml).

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

## Capture a playback log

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

## Check the Cube during playback

On Cube 3, run the first two commands while the title is still playing and
include the results. For Dolby Vision issues with Fire TV AV, also run the
last two commands. The last one requires root.

```sh
adb shell getprop ro.build.display.id
adb shell cat /sys/class/amhdmitx/amhdmitx0/hdmi_hdr_status
adb shell cat /sys/class/amhdmitx/amhdmitx0/dv_cap
adb shell su -c "cat /data/adb/modules/firetv_passthrough/video/fel-status.txt"
```

## Without ADB

Immediately after playback, select **Send app logs to
current server** under **More** in **Advanced Settings**. Download the file
named on screen from **Jellyfin Dashboard → Logs**. This shorter log can miss
system and decoder messages.

## Before you post

Turn off **Verbose logging** when you finish. Review the
log, MediaInfo report and screenshots. Remove server URLs, IP addresses,
access tokens, API keys, usernames, private file paths and device identifiers.
Keep timestamps, codec details and error messages. Attach the redacted files
to your report.

[Open a playback issue :material-arrow-right:](https://github.com/signde/Wholphin/issues/new?template=01-playback.yml){ .md-button .md-button--primary }
