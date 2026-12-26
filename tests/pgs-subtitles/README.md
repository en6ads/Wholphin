# Measuring how subtitles look on the Fire TV Cube

Everything needed to repeat the measurements of the PGS subtitle colours on a rooted Fire TV
Cube (3rd gen, PS7718). Nothing here goes into the app.

The Cube's chip can copy the picture as it leaves its video processing, just before HDMI.
The test videos show ten subtitle patches with known colours at the top of the picture, and
a script reads their brightness from the copy. No capture card or light meter is needed.

| File | What it is |
|---|---|
| `videos/sdr.mkv`, `hdr10.mkv`, `dv-p81.mkv` | the test videos: 4K, 23.976 fps, 64 s, on four backgrounds from black to bright |
| `recordings/` | our recordings on black, before and after the change |
| `read_recording.py` | reads a recording |
| `test_read_recording.py` | checks that script with our recordings and with made-up ones |
| `make_subtitles.py` | how the subtitle tracks were made |
| `patches.py` | what the videos show; the scripts share it |

The scripts need Python 3 and numpy.

## The subtitle tracks

| Track | What it is |
|---|---|
| Image | PGS with ordinary colours (BT.709), as on Blu-ray |
| Image 4K disc | PGS as on most 4K discs: BT.2020 with the HDR10 curve, white at 250 nits. Not in the SDR video |
| Styled | the same patches in ASS, drawn by libass |
| Text | a white bar in SRT |

## Without a Cube

```sh
cd tests/pgs-subtitles
python3 test_read_recording.py
python3 read_recording.py hdr10 recordings/hdr10-before.bin.gz recordings/hdr10-after.bin.gz
```

## On a Cube

The output has to be 2160p. For Dolby Vision the display has to take display-led Dolby Vision.

1. Get `capture.sh` and, for HDR10, its helper `vdinraw` from `tests/dv-black` in
   https://github.com/signde/firetv-passthrough/pull/15. The README there says how to build
   the helper. Copy both to `/data/local/tmp`.
2. Add the videos to Jellyfin, play one, and choose a subtitle track.
3. While the patches are on screen and the controls are hidden, run this in a root shell on
   the Cube (`adb shell`, then `su`), with `sdr`, `hdr10` or `dv` for the video that plays:

   ```sh
   sh /data/local/tmp/capture.sh image hdr10
   ```

   Record the SDR video first after a restart. That leaves the capture block's own HDR
   conversion off.
4. Copy the recording and read it:

   ```sh
   adb pull /data/local/tmp/bl/image.bin
   python3 tests/pgs-subtitles/read_recording.py hdr10 image.bin
   ```

5. Restart the Cube when you are done.

The background changes every 15 seconds, the subtitle comes back every 5. Our numbers were the
same on all four backgrounds.

## What to expect

White, on a Cube 3 with an LG G6:

| Track | SDR | HDR10 | Dolby Vision |
|---|---|---|---|
| Image, before | 81 % | 256 nits | 247 nits |
| Image, after | 99 % | 307 nits | 298 nits |
| Image 4K disc, after | - | 256 nits | 247 nits |
| Styled | 99 % | 307 nits | 298 nits |

Before, black was not black either, and the colours were off by about 4 % of white. Image 4K
disc was not measured before the change. By calculation its white came out at about 93 nits in
HDR10 and 83 in Dolby Vision.
