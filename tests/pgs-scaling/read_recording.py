"""Reads recordings of the test videos: do image subtitles reach the display in 4K, and how good are their outlines?

usage: python3 read_recording.py hdr10|dv RECORDING.bin[.gz]...

fine lines   how much of the difference between black and white is left in lines of one 4K pixel. 100 %: the subtitles are
             really shown in 4K. 0 %: they went through 1080p on the way.
letters      how far the picture is from the same letters drawn in 4K (root mean square, in steps of a 10-bit signal), in the
             part that both subtitles have; and the same for two calculated pictures, of the old and the new enlargement.
The recordings are made with capture.sh, see README.md.
"""

import gzip
import os
import sys

import numpy as np
from layout import FINE_HEIGHT, FINE_WIDTH, FINE_X, FINE_Y, GAP, HEIGHT, USUAL, WIDTH, X, Y, letters

LINES, COLUMNS = 248, 3840
LOW = {"hdr10": 64, "dv": 0}  # the code of black
RANGE = {"hdr10": 876, "dv": 4095}  # from there to the brightest


def pq(light):
    """light, 1 = 10,000 nits -> HDR10 signal"""
    m = np.maximum(light, 0) ** (2610 / 16384)
    return ((0.8359375 + 18.8515625 * m) / (1 + 18.6875 * m)) ** (2523 / 32)


def pq_inverse(signal):
    m = np.maximum(signal, 0) ** (32 / 2523)
    return (np.maximum(m - 0.8359375, 0) / (18.8515625 - 18.6875 * m)) ** (16384 / 2610)


BLACK = float(pq(0.0))


def picture(data, kind):
    """The first 248 lines: the brightness signal, 10-bit Y or 12-bit I, in the order the Cube 3 writes the pixels"""
    raw = np.frombuffer(data, np.uint8)
    if kind == "hdr10":  # each pair of pixels comes swapped
        return (raw.view("<u4").reshape(-1, 2)[:, ::-1].reshape(LINES, COLUMNS) >> 20 & 1023).astype(float)
    pixels = raw.reshape(-1, 8)[:, ::-1].reshape(LINES, COLUMNS, 3).astype(int)
    return (pixels[:, :, 0] << 4 | pixels[:, :, 1] & 15).astype(float)


def nits(code, kind):
    share = (code - LOW[kind]) / RANGE[kind]
    return float(pq_inverse(share if kind == "hdr10" else share * (1 - BLACK) + BLACK)) * 10000


def weights(x, blur, sharp):
    """The usual family of cubic filters: (1, 0) is the soft B-spline, (0, 0.5) the plain one of Catmull and Rom"""
    near = (12 - 9 * blur - 6 * sharp) * x**3 + (-18 + 12 * blur + 6 * sharp) * x**2 + 6 - 2 * blur
    far = (-blur - 6 * sharp) * x**3 + (6 * blur + 30 * sharp) * x**2 + (-12 * blur - 48 * sharp) * x + 8 * blur + 24 * sharp
    return np.where(x < 1, near, np.where(x < 2, far, 0)) / 6


def new_way(image):
    """Twice the size, as the shader in SharpSubtitles.kt does it. image: opacity, or white share times opacity"""
    image = np.pad(image, 4)
    height, width = image.shape
    y, x = (np.arange(2 * n) / 2 - 0.25 for n in (height, width))
    top, left = np.floor(y).astype(int), np.floor(x).astype(int)
    smoothed = plain = 0
    low, high = np.ones((2 * height, 2 * width)), np.zeros((2 * height, 2 * width))
    for j in range(-1, 3):
        for i in range(-1, 3):
            pixel = image[np.clip(top + j, 0, height - 1)][:, np.clip(left + i, 0, width - 1)]
            dy, dx = np.abs(y - top - j)[:, None], np.abs(x - left - i)[None]
            smoothed = smoothed + weights(dy, 1, 0) * weights(dx, 1, 0) * pixel
            plain = plain + weights(dy, 0, 0.5) * weights(dx, 0, 0.5) * pixel
            close = (dy < 1.5) & (dx < 1.5)
            low, high = np.where(close, np.minimum(low, pixel), low), np.where(close, np.maximum(high, pixel), high)
    span = np.maximum(high - low, 1e-4)
    steep = low + span * np.clip(((smoothed - low) / span - 0.5) * 2.8 + 0.5, 0, 1)
    share = np.clip((high - low - 0.15) / 0.35, 0, 1)
    share = share * share * (3 - 2 * share)
    return (np.clip(plain, low, high) * (1 - share) + steep * share)[8:-8, 8:-8]


def old_way(image):
    """Twice the size, as the chip does it with the app's 1080p layer: copies, and plain averages between them"""
    for axis in (0, 1):
        following = np.concatenate([np.take(image, range(1, image.shape[axis]), axis), np.take(image, [-1], axis)], axis)
        shape = [n * (2 if a == axis else 1) for a, n in enumerate(image.shape)]
        image = np.stack([image, (image + following) / 2], axis + 1).reshape(shape)
    return image


def expected(white, kind, behind):
    """The letters in each of the three ways, as they should be recorded. white, behind: codes"""
    peak = nits(white, kind)

    def code(share):
        return LOW[kind] + (white - LOW[kind]) * (pq(peak / 10000 * share**2.2) - BLACK) / (pq(peak / 10000) - BLACK)

    (share, opacity), (share_4k, opacity_4k) = letters("1080p"), letters("4k")
    new = new_way(opacity)
    new_share = np.clip(new_way(share * opacity) / np.maximum(new, 0.004), 0, 1) * (new > 0.004)
    ways = {
        "drawn in 4K": (code(share_4k) * opacity_4k, opacity_4k),
        "the new way": (code(new_share) * new, new),
        "the old way": (old_way(code(share) * opacity), old_way(opacity)),
    }
    return {name: color + (1 - a) * behind for name, (color, a) in ways.items()}


def read_lines(recording, kind, behind):
    """-> what is left of upright lines, level lines and the chequerboard, or None if this is another subtitle"""
    fields = []
    for k in range(4):
        left = FINE_X + k * (FINE_WIDTH + GAP)
        fields.append(recording[FINE_Y + 8 : FINE_Y + FINE_HEIGHT - 8, left + 8 : left + FINE_WIDTH - 8])
    step = RANGE[kind] / 876
    white = np.median(fields[3])
    if fields[3].std() > 4 * step or abs(white - behind) < 20 * step:
        return None
    even = [f[y::2, x::2].mean() for f, y, x in ((fields[0], 0, 0), (fields[1], 0, 0), (fields[2], 0, 0))]
    odd = [f[y::2, x::2].mean() for f, y, x in ((fields[0], 0, 1), (fields[1], 1, 0), (fields[2], 0, 1))]
    return [abs(a - b) / (white - LOW[kind]) for a, b in zip(even, odd)]


def read_letters(recording, kind, behind):
    """-> white in nits, whether it is the wide subtitle, and the distance to each of the expected pictures; None without letters"""
    share, _ = letters("4k")
    around = [np.roll(share, (y, x), (0, 1)) for y in (-1, 0, 1) for x in (-1, 0, 1)]
    part = recording[2 * Y : 2 * (Y + HEIGHT), 2 * X : 2 * (X + WIDTH)]
    if np.abs(part - behind).max() < 30:
        return None
    usual = np.s_[:, : 2 * USUAL - 8]
    white = float(np.median(part[usual][np.min(around, 0)[usual] > 0.995]))
    wide = bool(np.abs(part[:, 2 * USUAL + 12 :] - behind).max() > 30)
    off = {}
    for name, want in expected(white, kind, behind).items():
        want = want[usual]
        tries = []
        for y in (-2, -1, 0, 1, 2):  # the old way moves the letters by a pixel
            for x in (-2, -1, 0, 1, 2):
                got = recording[2 * Y + y :, 2 * X + x :][: want.shape[0], : want.shape[1]]
                tries.append(np.sqrt(((got - want) ** 2).mean()))
        off[name] = float(min(tries)) * 876 / RANGE[kind]
    return nits(white, kind), wide, off


def read(data, kind):
    recording = picture(data, kind)
    behind = float(np.median(recording[2 * Y + 2 : 240, 60:200]))
    left = read_lines(recording, kind, behind)
    return ("lines", left) if left else ("letters", read_letters(recording, kind, behind))


def report(name, kind, result):
    if result[1] is None:
        return f"{name}: no subtitle in the picture"
    if result[0] == "lines":
        return f"{name}: fine lines, {result[1][0]:.0%} left of upright, {result[1][1]:.0%} of level ones, {result[1][2]:.0%} of a chequerboard"
    white, wide, off = result[1]
    parts = ", ".join(f"{n} {v:.1f}" for n, v in off.items())
    return f"{name}: {'wide letters' if wide else 'letters of usual width'}, white {white:.0f} nits. Distance to {parts}"


def main():
    if len(sys.argv) < 3 or sys.argv[1] not in LOW:
        raise SystemExit(__doc__)
    for path in sys.argv[2:]:
        with gzip.open(path) if path.endswith(".gz") else open(path, "rb") as f:
            print(report(os.path.basename(path), sys.argv[1], read(f.read(), sys.argv[1])))


if __name__ == "__main__":
    main()
