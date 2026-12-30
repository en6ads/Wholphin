# TrueHD seamless branching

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

## Check the result

Replay the same scene from a few seconds before the cut. Check for continuous sound across the join and lip sync after seeking. If the receiver shows PCM, check [HDMI passthrough](passthrough.md) first.

Offloaded and tunneled tracks still use the system packer. The setting has no effect on DTS-HD, Dolby Digital Plus or music.
