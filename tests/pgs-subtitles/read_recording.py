"""Reads recordings of the test videos: how bright each subtitle patch is, and whether greys and colours are right.

usage: python3 read_recording.py sdr|hdr10|dv RECORDING.bin[.gz]...

HDR10 and Dolby Vision: nits, as the display is told to show them. SDR: per cent of the display's white.
The recordings are made with capture.sh, see README.md.
"""

import gzip
import os
import sys

import numpy as np
from patches import CHECK, CHECK_BOXES, HEIGHT, PATCHES, TO_BT2020, WIDTH, X, Y, pq, pq_inverse

LINES, COLUMNS = 248, 3840
# Dolby Vision: BT.2020 to L, M, S and on to I, P, T, with the matrices of Fire OS's Dolby library
A, B = 17128 / 16384, -372 / 16384
LMS = np.array([[A, B, B], [B, A, B], [B, B, A]]) @ np.array([[1688, 2146, 262], [683, 2951, 462], [99, 309, 3688]]) / 4096
IPT = np.array([[0.4, 0.4, 0.2], [4.455, -4.851, 0.396], [0.8056, 0.3572, -1.1628]])
BLACK = float(pq(0.0))


def planes(data, kind):
    """The first 248 lines as three planes: 10-bit Y, Cb, Cr or 12-bit I, P, T, in the order the Cube 3 writes them"""
    raw = np.frombuffer(data, np.uint8)
    if kind != "dv":
        words = raw.view("<u4").reshape(-1, 2)[:, ::-1].reshape(LINES, COLUMNS)  # each pair of pixels comes swapped
        return np.stack([words >> 20 & 1023, words >> 10 & 1023, words & 1023]).astype(float)
    pixels = raw.reshape(-1, 8)[:, ::-1].reshape(LINES, COLUMNS, 3).astype(int)
    half = [pixels[:, :, k // 2] >> (0 if k % 2 else 4) & 15 for k in range(6)]
    i = half[0] << 8 | half[1] << 4 | half[3]
    pt = half[4] << 8 | half[5] << 4 | half[2]
    return np.stack([i, np.repeat(pt[:, 0::2], 2, 1), np.repeat(pt[:, 1::2], 2, 1)]).astype(float)


def rgb_of_yuv(samples, kind):
    y, cb, cr = ((samples[:, k] - o) / r for k, o, r in ((0, 64, 876), (1, 512, 896), (2, 512, 896)))
    a, b, c, d = (1.5748, 0.18732, 0.46812, 1.8556) if kind == "sdr" else (1.4746, 0.16455, 0.57135, 1.8814)
    return np.stack([y + a * cr, y - b * cb - c * cr, y + d * cb], 1)


def light(samples, kind):
    """samples -> linear red, green, blue: nits in BT.2020, or for SDR shares of white in BT.709"""
    samples = np.asarray(samples, float)
    if kind == "dv":
        i = samples[:, 0] / 4095 * (1 - BLACK) + BLACK
        lms = np.stack([i, (samples[:, 1] - 2048) / 4095, (samples[:, 2] - 2048) / 4095], 1) @ np.linalg.inv(IPT).T
        return pq_inverse(lms) @ np.linalg.inv(LMS).T * 10000
    rgb = rgb_of_yuv(samples, kind)
    return np.clip(rgb, 0, 1.1) ** 2.4 if kind == "sdr" else pq_inverse(np.clip(rgb, 0, 1)) * 10000


def dolby_vision(samples):
    """10-bit HDR10 samples -> the 12-bit I, P, T that the Cube makes of them"""
    ipt = pq(pq_inverse(np.clip(rgb_of_yuv(np.asarray(samples, float), "hdr10"), 0, 1)) @ LMS.T) @ IPT.T
    ipt[:, 0] = (ipt[:, 0] - BLACK) / (1 - BLACK)
    return ipt * 4095 + [0, 2048, 2048]


def middle(picture, top, bottom, left, right):
    return np.median(picture[:, top:bottom, left:right], (1, 2))


def is_test_video(picture, kind):
    want = np.array(CHECK, float) if kind != "dv" else dolby_vision(CHECK)
    got = np.array([middle(picture, *box) for box in CHECK_BOXES])
    return np.abs(got - want).mean() < (60 if kind == "dv" else 12)


def brightness(rgb, kind):
    return rgb @ ([0.2126, 0.7152, 0.0722] if kind == "sdr" else [0.2627, 0.6780, 0.0593])


def read(data, kind):
    """-> None without a subtitle, otherwise the light of each patch, the curve of the greys, and how far the colours are off"""
    picture = planes(data, kind)
    if not is_test_video(picture, kind):
        raise SystemExit("this is not one of the test videos, or not in the format given")
    box = [(2 * Y + 28, 2 * (Y + HEIGHT) - 28, 2 * (X + i * WIDTH) + 48, 2 * (X + (i + 1) * WIDTH) - 48) for i in range(len(PATCHES))]
    rgb = light([middle(picture, *b) for b in box], kind)
    behind = light([middle(picture, 2 * Y + 20, 2 * (Y + HEIGHT) - 20, 40, 200)], kind)
    nits = brightness(rgb, kind)
    if np.abs(nits - brightness(behind, kind)[0]).max() < (0.001 if kind == "sdr" else 0.05):
        return None
    shares = nits[1:4] / nits[0]
    curve = float(np.mean(np.log(shares) / np.log([0.75, 0.5, 0.25])))
    # Black has to be black; then the colours are compared as shares of white
    want = np.array([c for _, c, _ in PATCHES[5:9]], float) ** curve @ (np.eye(3) if kind == "sdr" else TO_BT2020.T)
    return dict(nits=nits, curve=curve, colors=float(np.abs(rgb[5:9] / nits[0] - want).mean()), behind=float(brightness(behind, kind)[0]))


def report(name, kind, r):
    if r is None:
        return f"{name}: no subtitle in the picture"
    unit, scale = (" %", 100) if kind == "sdr" else (" nits", 1)
    parts = [f"{p[0]} {n * scale:.1f}" for p, n in zip(PATCHES[1:], r["nits"][1:])]
    black = "black is black" if r["nits"][4] < 0.0002 * r["nits"][0] else "BLACK IS NOT BLACK"
    colors = "colours right" if r["colors"] < 0.015 else f"COLOURS OFF by {r['colors']:.1%} of white on average"
    return f"{name}: white {r['nits'][0] * scale:.0f}{unit}, curve {r['curve']:.2f}, {black}, {colors}\n    " + ", ".join(parts)


def main():
    if len(sys.argv) < 3 or sys.argv[1] not in ("sdr", "hdr10", "dv"):
        raise SystemExit(__doc__)
    for path in sys.argv[2:]:
        with gzip.open(path) if path.endswith(".gz") else open(path, "rb") as f:
            print(report(os.path.basename(path), sys.argv[1], read(f.read(), sys.argv[1])))


if __name__ == "__main__":
    main()
