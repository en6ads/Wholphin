# HDMI passthrough

Passthrough sends the compressed soundtrack over HDMI for your receiver or soundbar to decode. Use a track and format that the entire HDMI chain supports.

## Check one title

1. Set Fire OS audio to **Best Available**. In Wholphin FEL, use ExoPlayer and leave **Always downmix to stereo** off.
2. Select the original TrueHD or DTS-HD MA track. Check the Jellyfin dashboard during playback. If the server converts the audio, note its reason.
3. Press **Menu** on the remote to see the [audio output](../interface.md#playback-overlay). Compare it with the input format on the receiver or soundbar. Jellyfin can send the original file while the player decodes audio locally.
4. If you see PCM, check the formats your TV passes over eARC. When possible, compare with the Cube connected directly to the receiver.

## Format differences

| Track | What to check |
| --- | --- |
| TrueHD with Atmos | The connected system must accept the track’s sample rate. Local PCM decoding loses Atmos objects. If you hear brief cuts, try the [TrueHD packer](truehd.md). |
| DTS-HD MA or DTS:X | The HDMI chain must advertise eight-channel DTS-HD at 192 kHz for the Fire TV AV system packer. A physical 5.1 speaker layout is fine. A core-only device can report DTS instead. |
| Dolby Digital or Dolby Digital Plus | If the server converts the track to AAC, the module cannot recover the original bitstream. Check the playback decision first. |

## Seeking and display changes

Wholphin reconnects audio when the HDMI route changes during refresh rate or Dolby Vision transitions. On Cube 3 it starts fresh audio sessions after TrueHD and DTS-HD seeks, uses smaller DTS-HD buffers to avoid allocation failures and corrects playback timing for 96 and 192 kHz DTS-HD.

[Fire TV AV passthrough guide](https://signde.github.io/firetv-passthrough/audio/passthrough/) · [Troubleshoot playback](../troubleshooting/playback.md)
