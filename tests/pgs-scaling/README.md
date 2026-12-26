# Measuring how sharp image subtitles are on the Fire TV Cube

Everything needed to repeat the measurements of the 4K subtitle layer on a rooted Fire TV Cube
(3rd gen, PS7718). Nothing here goes into the app.

The Cube's chip can copy the picture as it leaves its video processing, just before HDMI. The test
videos show letters and very fine lines as PGS subtitles at the top of the picture, and a script
reads from the copy how much of them is left. No capture card is needed.

| File | What it is |
|---|---|
| `videos/hdr10.mkv`, `dv-p81.mkv` | the test videos: 4K, 23.976 fps, 64 s, on four backgrounds from black to bright |
| `recordings/` | our recordings, before the change (or with the setting off) and after |
| `read_recording.py` | reads a recording |
| `test_read_recording.py` | checks that script with our recordings and with made-up ones |
| `make_subtitles.py` | how the subtitle track was made |
| `layout.py` | what the videos show; the scripts share it |
| `letters-1080p.png`, `letters-4k.png` | the letters as in the subtitle, and drawn at twice the size: white share, and opacity as the alpha channel |

The scripts need Python 3, numpy and Pillow.

## The subtitles

A new one every five seconds:

| From | Subtitle |
|---|---|
| 0, 10, 25, 30, 40, 45, 60 s | two lines of letters across most of the screen, made for 1920 x 1080 like those on discs |
| 15, 55 s | the left part of them, as wide as usual subtitles |
| 5, 20, 35, 50 s | lines of one pixel (upright, level, chequerboard) in a subtitle made for 3840 x 2160. If the subtitle goes through 1080p on its way, they become a plain grey |

## Without a Cube

```sh
cd tests/pgs-scaling
python3 test_read_recording.py
python3 read_recording.py hdr10 recordings/hdr10-*.gz
```

## On a Cube

The output has to be 2160p. For Dolby Vision the display has to take display-led Dolby Vision.

1. Get `capture.sh` and, for HDR10, its helper `vdinraw` from `tests/dv-black` in
   https://github.com/signde/firetv-passthrough/pull/15. The README there says how to build
   the helper. Copy both to `/data/local/tmp`.
2. In Wholphin, turn on **Sharper image subtitles** (Experimental settings). Add the videos to
   Jellyfin and play one.
3. While the subtitle you want is on screen and the controls are hidden, run this in a root shell
   on the Cube (`adb shell`, then `su`), with `hdr10` or `dv` for the video that plays:

   ```sh
   sh /data/local/tmp/capture.sh letters hdr10
   ```

4. Copy the recording and read it:

   ```sh
   adb pull /data/local/tmp/bl/letters.bin
   python3 tests/pgs-scaling/read_recording.py hdr10 letters.bin
   ```

5. Restart the Cube when you are done.

While a subtitle is on screen, `dumpsys SurfaceFlinger` should list its layer as `Device`. `Client`
means that the graphics chip draws it into the app's 1080p layer, and the 4K detail is lost.

## What to expect

On a Cube 3 with an LG G6. The letters are compared on the 1 nit background, the wide ones on black:

| | HDR10, off | HDR10, on | Dolby Vision, off | Dolby Vision, on |
|---|---|---|---|---|
| Fine lines left | 0 % | 100 % | 0 % | 98 % |
| Letters of usual width, distance to the same drawn in 4K | 66 | 24 | 64 | 24 |
| Wide letters | 65 | 44 | 63 | 43 |

The distance is in steps of a 10-bit signal, over the part that both subtitles have. The Dolby Vision
recording from before the change shows the wide letters: without the 4K layer the width makes no
difference.

Our recordings were made with the PGS colours fixed as well (`tests/pgs-subtitles`, a separate pull request).
Without that, white is dimmer and black not quite black, and the distances to the letters come out a
little different. The fine lines tell the same either way.
