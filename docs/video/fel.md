# Dolby Vision FEL and MEL

For native Profile 7, use ExoPlayer with a compatible Cube 3, an active Fire TV AV FEL helper and an unencrypted file. Start with a movie at 23.976 or 24 fps. We haven’t validated 4K60 FEL playback.

## How the two layers work

**Full Enhancement Layer (FEL)** carries extra picture information. The Cube decodes the base layer and enhancement layer separately in hardware, then combines them in its Dolby Vision composer.

**Minimal Enhancement Layer (MEL)** uses the base picture and original Profile 7 Dolby Vision metadata. A second picture decoder is unnecessary. Both paths keep the original Profile 7 metadata.

## Verify playback

1. Check that the [Fire TV AV helper status](https://signde.github.io/firetv-passthrough/help/#check-module-status) starts with `READY`. Check the HDMI path if the Cube cannot see a Dolby Vision display.
2. Start a known FEL title. Open the Jellyfin dashboard and check the session. **Direct Play** is the simplest test. A video transcode removes the enhancement layer.
3. Press **Menu** (☰) on the remote. Check the [playback overlay](../interface.md#playback-overlay) for the Dolby Vision decoder and enhancement layer. A TV’s Dolby Vision badge alone cannot tell you whether the Cube combined both layers.
4. For a visual check, play the red **Dolby Vision FEL TEST ST DL P7 V3** pattern. Look for lighter **FEL** lettering on the red background.

!!! warning "Unsupported test clip"
    `DV FEL All Layers Test (Woman at 80s).mkv` uses different picture ordering and GOP structures in its two layers. It violates the [Profile 7 alignment requirement](https://signde.github.io/firetv-passthrough/help/limitations/). Use the red pattern for this check.

If Jellyfin converts the video or you see HDR10, follow the [playback checks](../troubleshooting/playback.md). For the decoder implementation, see [native playback](../development/native.md).
