"""Makes pairs of 4K test videos: one with color on the upper of two lines, one with color in the middle between them.

The header of the HEVC videos says top-left (upper line) both times. The header of the AV1 videos is wrong both times.

usage: python3 make_videos.py [OUT_FOLDER] [FORMAT...]
formats: hdr10 (HEVC, 10 bits), sdr8 (HEVC, 8 bits), sdr10 (HEVC, 10 bits), av1 (HDR10); without one: hdr10 and av1
needs numpy, and ffmpeg with libx265 and libsvtav1; another ffmpeg: FFMPEG=/path/to/ffmpeg
"""

import os
import subprocess
import sys

import numpy as np

WIDTH, HEIGHT = 3840, 2160
PICTURES, FRAMES = 24, 24  # 24 pictures, each shown for about a second, with a key frame at its start
HERE = os.path.dirname(os.path.abspath(__file__))


def soft(plane, times=3):
    """rounds the edges, the same upwards and downwards"""
    for _ in range(times):
        for axis in 0, 1:
            before, after = np.roll(plane, 1, axis), np.roll(plane, -1, axis)
            plane = (before + 2 * plane + after) / 4
    return plane


def shapes(number):
    """discs and slanted bars, each with its own brightness and color, at full resolution: Y, Cb, Cr"""
    random = np.random.default_rng(100 + number)
    planes = np.zeros((3, HEIGHT, WIDTH), np.float32)
    planes[0] = 380
    for _ in range(260):
        color = random.uniform(150, 720), random.uniform(-70, 70), random.uniform(-70, 70)
        row, column, size = random.uniform(0, HEIGHT), random.uniform(0, WIDTH), random.uniform(40, 200)
        top, bottom = int(max(row - size, 0)), int(min(row + size, HEIGHT))
        left, right = int(max(column - size, 0)), int(min(column + size, WIDTH))
        y, x = np.mgrid[top:bottom, left:right].astype(np.float32)
        y, x, angle = y - row, x - column, random.uniform(0, np.pi)
        disc = random.random() < 0.6
        inside = np.hypot(y, x) < size if disc else np.abs(y * np.cos(angle) + x * np.sin(angle)) < size * 0.3
        for plane, value in zip(planes, color):
            plane[top:bottom, left:right][inside] = value
    return np.stack([soft(plane) for plane in planes])


def picture(number, place, bits=10):
    """4:2:0 with the color taken around the upper line, or around the middle between two lines"""
    planes = shapes(number)
    color = np.pad(planes[1:], ((0, 0), (1, 2), (1, 1)), "edge")
    color = ((color[:, :, :-2] + 2 * color[:, :, 1:-1] + color[:, :, 2:]) / 4)[:, :, ::2]  # sideways on the left column
    if place == "upper":
        color = (color[:, :-3] + 2 * color[:, 1:-2] + color[:, 2:-1]) / 4
    else:
        color = (color[:, 1:-2] + color[:, 2:-1]) / 2
    brightness, color = np.clip(planes[0], 64, 940), 512 + color[:, ::2]
    if bits == 8:
        return np.round(brightness / 4).astype("u1").tobytes() + np.round(color / 4).astype("u1").tobytes()
    return np.round(brightness).astype("<u2").tobytes() + np.round(color).astype("<u2").tobytes()


def make(place, path, kind="hdr10"):
    bits = 8 if kind == "sdr8" else 10
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-y", "-f", "rawvideo"]
    command += ["-pix_fmt", "yuv420p" if bits == 8 else "yuv420p10le", "-s", f"{WIDTH}x{HEIGHT}", "-r", "24000/1001", "-i", "-"]
    if kind == "av1":
        # Little compression: AV1 predicts color from the average of both lines, which draws the result to the middle.
        command += ["-vf", "setparams=range=tv:color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc", "-c:v", "libsvtav1"]
        command += ["-preset", "8", "-crf", "16", "-g", str(FRAMES), "-svtav1-params", "scd=0:pred-struct=1"]
        command += ["-bsf:v", f"av1_metadata=chroma_sample_position={'vertical' if place == 'upper' else 'colocated'}"]
    else:
        header = f"keyint={FRAMES}:min-keyint={FRAMES}:scenecut=0:chromaloc=2:"
        if kind == "hdr10":
            header += (
                "colorprim=bt2020:transfer=smpte2084:"
                "colormatrix=bt2020nc:range=limited:hdr10=1:repeat-headers=1:max-cll=1000,400:log-level=error:"
                "master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50)"
            )
        else:
            header += "colorprim=bt709:transfer=bt709:colormatrix=bt709:range=limited:repeat-headers=1:log-level=error"
        command += ["-c:v", "libx265", "-preset", "fast", "-crf", "20", "-x265-params", header]
    command += ["-map_metadata", "-1", "-fflags", "+bitexact", path]
    encoder = subprocess.Popen(command, stdin=subprocess.PIPE)
    for number in range(PICTURES):
        data = picture(number, place, bits)
        for _ in range(FRAMES):
            encoder.stdin.write(data)
    encoder.stdin.close()
    if encoder.wait() != 0:
        sys.exit("ffmpeg failed")


if __name__ == "__main__":
    folder = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, "videos")
    os.makedirs(folder, exist_ok=True)
    for kind in sys.argv[2:] or ["hdr10", "av1"]:
        for place in "upper", "middle":
            name = f"{place}.mkv" if kind == "hdr10" else f"{place}-{kind}.mkv"
            make(place, os.path.join(folder, name), kind)
            print(name, "done", flush=True)
