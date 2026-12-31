# Test videos for "Measure 4K color position"

Four short 4K HDR10 videos (23.976 fps, 24 s, no sound) with the same 24 made-up pictures of colored shapes. Nothing here
goes into the app.

| File | Header | Where the color really is |
|---|---|---|
| `videos/upper.mkv` | upper line | upper line |
| `videos/middle.mkv` | upper line | middle between the two lines |
| `videos/upper-av1.mkv` | middle | upper line |
| `videos/middle-av1.mkv` | upper line | middle between the two lines |

`make_videos.py` made them (Python 3, numpy, ffmpeg with libx265 and libsvtav1). It can also make the HEVC pair in SDR with
8 or 10 bits.

## On a Fire TV Cube (3rd gen)

1. Add the videos to a Jellyfin library.
2. In Wholphin, turn on **Measure 4K color position** in Experimental settings.
3. Open the page of one of the videos, not the player, and wait about 15 seconds.
4. Read the result:

```sh
adb shell "logcat -d | grep 'Color position'"
```

`middle.mkv` gives `Color position: MIDDLE` with a height near 0.5, `upper.mkv` gives `UPPER_LINE` with a height near 0.
"header 2" is the top-left of the file.

With the module's **Vertical chroma position** on, playing `middle.mkv` then uses the middle, and `upper.mkv` the upper line.

`upper-av1.mkv` gives `UPPER_LINE` ("header 0") and then plays with the upper line. `middle-av1.mkv` gives `MIDDLE`, but plays
by its header: on AV1 a middle is not trusted, because AV1's compression draws the color of other films there too.

A result is stored once per file; clearing the app's data or replacing the file measures it again.
