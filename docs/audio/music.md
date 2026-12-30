# Music and FLAC

**Play All** and individual songs follow the same playback rules.

## What Jellyfin sends

Wholphin requests direct playback for supported music formats. When Jellyfin
needs to convert a song, Wholphin requests FLAC if the estimated bitrate
fits your limit, or AAC otherwise. The stereo downmix and AC-3 preferences
also apply. **Use AC3 for surround sound audio** leaves stereo songs alone.

## What the Cube decodes

On Cube 3, Wholphin uses FFmpeg for both 16-bit and 24-bit FLAC when available.
The built-in Android decoder discards the lowest eight bits of 24-bit samples.
For movies, selecting **Never use FFmpeg decoders** keeps the Android decoder.
The final PCM format depends on the audio output path and connected equipment.

If your receiver reports 48 kHz for a 44.1 kHz song, check the [native-rate PCM options in Fire TV AV](https://signde.github.io/firetv-passthrough/audio/native-rate-pcm/). Fire OS can still resample audio when Jellyfin reports Direct Play.

## External USB DAC

On PS7718.5826N, Fire TV AV v0.3.0 adds experimental [Direct USB DAC output](https://signde.github.io/firetv-passthrough/audio/usb-dac/) for stereo PCM. Wholphin can supply float stereo, which needs the matching Zygisk companion for direct USB output. For float stereo over HDMI, the main module alone supports native rates.

Read the module’s volume precautions before enabling direct USB output. Keep **USB DAC volume control** on for headphones. Line output runs at full volume.
