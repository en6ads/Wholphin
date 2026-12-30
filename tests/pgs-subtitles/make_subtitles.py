"""Makes the subtitle tracks of the test videos and puts them on a video.

usage: python3 make_subtitles.py VIDEO.mkv OUT.mkv [--sdr]      (takes picture and sound from VIDEO.mkv; needs ffprobe and mkvmerge)
"""

import os
import struct
import subprocess
import sys
import tempfile

import numpy as np
from patches import HEIGHT, PATCHES, TO_BT2020, WIDTH, X, Y, pq


def ordinary(rgb):
    """8-bit Y, Cr, Cb of BT.709, as Blu-rays have them"""
    r, g, b = rgb
    y = 0.2126 * r + 0.7152 * g + 0.0722 * b
    return round(16 + 219 * y), round(128 + 224 * (r - y) / 1.5748), round(128 + 224 * (b - y) / 1.8556)


def disc_4k(rgb, white=250):
    """The same colour as most 4K discs have it: BT.2020 with the HDR10 curve. 250 nits is the median white of 98 discs."""
    r, g, b = pq(TO_BT2020 @ np.array(rgb, float) ** 2.2 * white / 10000)
    y = 0.2627 * r + 0.6780 * g + 0.0593 * b
    return round(16 + 219 * y), round(128 + 224 * (r - y) / 1.4746), round(128 + 224 * (b - y) / 1.8814)


def starts(seconds):
    """a new subtitle every five seconds, so that it is also there after a jump"""
    return np.arange(0.1, seconds - 1, 5)


def pgs(path, seconds, palette):
    width = WIDTH * len(PATCHES)
    row = b"".join(bytes([0, 0xC0 | WIDTH >> 8, WIDTH & 255, i + 1]) for i in range(len(PATCHES))) + b"\0\0"
    window = struct.pack(">BBHHHH", 1, 0, X, Y, width, HEIGHT)
    colors = b"\0\0" + b"".join(bytes([i + 1, *palette(c), round(255 * a)]) for i, (_, c, a) in enumerate(PATCHES))
    picture = struct.pack(">HBB", 0, 0, 0xC0) + struct.pack(">I", len(row) * HEIGHT + 4)[1:]
    picture += struct.pack(">HH", width, HEIGHT) + row * HEIGHT

    def section(time, kind, data):
        return b"PG" + struct.pack(">IIBH", round(time * 90000), 0, kind, len(data)) + data

    def composition(number, state, objects):
        return struct.pack(">HHBHBBBB", 1920, 1080, 0x10, number, state, 0, 0, objects)

    with open(path, "wb") as f:
        for n, s in enumerate(starts(seconds)):
            f.write(section(s, 0x16, composition(n, 0x80, 1) + struct.pack(">HBBHH", 0, 0, 0, X, Y)))
            f.write(section(s, 0x17, window) + section(s, 0x14, colors) + section(s, 0x15, picture) + section(s, 0x80, b""))
        s = seconds - 0.5
        f.write(section(s, 0x16, composition(n + 1, 0, 0)) + section(s, 0x17, window) + section(s, 0x80, b""))


def stamp(seconds, comma):
    c = round(seconds * 100)
    h, m, s = c // 360000, c // 6000 % 60, c // 100 % 60
    return f"{h:02d}:{m:02d}:{s:02d},{c % 100:02d}0" if comma else f"{h}:{m:02d}:{s:02d}.{c % 100:02d}"


ASS = """[Script Info]
ScriptType: v4.00+
PlayResX: 1920
PlayResY: 1080
YCbCr Matrix: None
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,48,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,7,0,0,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


def ass(path, seconds):
    """the same patches as drawings, which libass shows in exactly these colours"""
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(ASS)
        for s in starts(seconds):
            times = f"{stamp(s, False)},{stamp(min(s + 5, seconds - 0.5), False)}"
            for i, (_, (r, g, b), a) in enumerate(PATCHES):
                color = f"\\1c&H{round(b * 255):02X}{round(g * 255):02X}{round(r * 255):02X}&\\1a&H{255 - round(a * 255):02X}&"
                shape = f"m 0 0 l {WIDTH} 0 {WIDTH} {HEIGHT} 0 {HEIGHT}"
                place = f"\\an7\\pos({X + i * WIDTH},{Y})\\bord0\\shad0"
                f.write(f"Dialogue: {i},{times},Default,,0,0,0,,{{{place}{color}\\p1}}{shape}{{\\p0}}\n")


def srt(path, seconds):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for n, s in enumerate(starts(seconds)):
            f.write(f"{n + 1}\n{stamp(s, True)} --> {stamp(min(s + 5, seconds - 0.5), True)}\n{{\\an8}}{chr(0x2588) * 24}\n\n")


def main():
    video, out = [a for a in sys.argv[1:] if not a.startswith("--")]
    probe = ["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "format=duration", "-of", "csv=p=0", video]
    seconds = float(subprocess.run(probe, capture_output=True, text=True, check=True).stdout.split()[0])
    with tempfile.TemporaryDirectory() as folder:
        tracks = [("Image", "image.sup", lambda p: pgs(p, seconds, ordinary)), ("Styled", "styled.ass", lambda p: ass(p, seconds))]
        tracks.append(("Text", "text.srt", lambda p: srt(p, seconds)))
        if "--sdr" not in sys.argv:
            tracks.append(("Image 4K disc", "disc.sup", lambda p: pgs(p, seconds, disc_4k)))
        command = ["mkvmerge", "-q", "-o", out, "-S", video]
        for name, file, make in tracks:
            path = os.path.join(folder, file)
            make(path)
            command += ["--language", "0:eng", "--track-name", f"0:{name}", "--default-track", f"0:{'yes' if name == 'Image' else 'no'}", path]
        subprocess.run(command, check=True)


if __name__ == "__main__":
    main()
