"""Makes the subtitle track of the test videos and puts it on a video.

usage: python3 make_subtitles.py VIDEO.mkv OUT.mkv      (takes picture and sound from VIDEO.mkv; needs ffprobe and mkvmerge)
"""

import os
import struct
import subprocess
import sys
import tempfile

import numpy as np
from layout import FINE_X, FINE_Y, USUAL, X, Y, fine_lines, letters


def letter_image():
    """palette numbers: 1 to 120 opaque from black to white, 121 to 240 black from faint to opaque; and the colours"""
    white, opacity = letters("1080p")
    opaque = 1 + np.round(white * 119)
    edge = 121 + np.round(np.clip(opacity, 1 / 120, 1) * 120 - 1)
    image = np.where(opacity < 0.004, 0, np.where((opacity > 0.996) | (white > 0.02), opaque, edge)).astype(int)
    palette = {1 + k: (k / 119, 1) for k in range(120)} | {121 + k: (0, (k + 1) / 120) for k in range(120)}
    return image, palette


def run(color, length):
    if color and length < 3:
        return bytes([color] * length)
    short = [length] if length < 64 else [0x40 | length >> 8, length & 255]
    return bytes([0, short[0] | (0x80 if color else 0), *short[1:], *([color] if color else [])])


def encoded(image):
    lines = []
    for row in image:
        starts = np.concatenate([[0], np.flatnonzero(np.diff(row)) + 1])
        lengths = np.diff(np.concatenate([starts, [len(row)]]))
        lines.append(b"".join(run(c, n) for c, n in zip(row[starts].tolist(), lengths.tolist())) + b"\0\0")
    return b"".join(lines)


def section(time, kind, data):
    return b"PG" + struct.pack(">IIBH", round(time * 90000), 0, kind, len(data)) + data


def subtitle(time, number, image, palette, plane, place):
    height, width = image.shape
    data = struct.pack(">HH", width, height) + encoded(image)
    composition = struct.pack(">HHBHBBBB", *plane, 0x10, number, 0x80, 0, 0, 1) + struct.pack(">HBBHH", 0, 0, 0, *place)
    colors = b"".join(bytes([i, round(16 + 219 * white), 128, 128, round(255 * a)]) for i, (white, a) in palette.items())
    out = section(time, 0x16, composition)
    out += section(time, 0x17, struct.pack(">BBHHHH", 1, 0, *place, width, height)) + section(time, 0x14, b"\0\0" + colors)
    for at in range(0, len(data), 65000):
        flags = (0x80 if at == 0 else 0) | (0x40 if at + 65000 >= len(data) else 0)
        size = struct.pack(">I", len(data))[1:] if at == 0 else b""
        out += section(time, 0x15, struct.pack(">HBB", 0, 0, flags) + size + data[at : at + 65000])
    return out + section(time, 0x80, b"")


def pgs(path, seconds):
    image, palette = letter_image()
    wide = (image, palette, (1920, 1080), (X, Y))
    usual = (image[:, :USUAL], palette, (1920, 1080), (X, Y))
    fine = (fine_lines(), {1: (0, 1), 2: (1, 1)}, (3840, 2160), (FINE_X, FINE_Y))
    with open(path, "wb") as f:
        for n, time in enumerate(np.arange(0.1, seconds - 1, 5)):
            f.write(subtitle(time, n, *(fine if n % 3 == 1 else usual if n in (3, 11) else wide)))
        end = seconds - 0.5
        f.write(section(end, 0x16, struct.pack(">HHBHBBBB", 1920, 1080, 0x10, n + 1, 0, 0, 0, 0)))
        f.write(section(end, 0x17, struct.pack(">BBHHHH", 1, 0, X, Y, USUAL, 84)) + section(end, 0x80, b""))


def main():
    video, out = sys.argv[1:]
    probe = ["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "format=duration", "-of", "csv=p=0", video]
    seconds = float(subprocess.run(probe, capture_output=True, text=True, check=True).stdout.split()[0])
    with tempfile.TemporaryDirectory() as folder:
        path = os.path.join(folder, "letters.sup")
        pgs(path, seconds)
        track = ["--language", "0:eng", "--track-name", "0:Image", "--default-track", "0:yes", path]
        subprocess.run(["mkvmerge", "-q", "-o", out, "-S", video, *track], check=True)


if __name__ == "__main__":
    main()
