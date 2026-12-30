"""Checks read_recording.py with our recordings and with made-up ones.  usage: python3 test_read_recording.py"""

import gzip
import os

import numpy as np
import read_recording as R
from patches import CHECK, HEIGHT, PATCHES, TO_BT2020, WIDTH, X, Y, pq

HERE = os.path.dirname(os.path.abspath(__file__))
RECORDINGS = {  # white, black is black, colours right
    "sdr-before": (0.81, False, False),
    "sdr-after": (0.99, True, True),
    "hdr10-before": (256, False, False),
    "hdr10-after": (307, True, True),
    "hdr10-styled": (307, True, True),
    "hdr10-4k-disc-after": (256, True, True),
    "dv-before": (247, False, False),
    "dv-after": (298, True, True),
    "dv-4k-disc-after": (247, True, True),
}


def samples(light, kind):
    """linear light -> 10-bit Y, Cb, Cr"""
    light = np.asarray(light, float)
    signal = np.clip(light, 0, 1) ** (1 / 2.4) if kind == "sdr" else np.where(light <= 0, 0, pq(light / 10000))
    kr, kg, kb = (0.2126, 0.7152, 0.0722) if kind == "sdr" else (0.2627, 0.6780, 0.0593)
    y = signal @ [kr, kg, kb]
    cb, cr = (signal[..., 2] - y) / (2 - 2 * kb), (signal[..., 0] - y) / (2 - 2 * kr)
    return np.stack([64 + 876 * y, 512 + 896 * cb, 512 + 896 * cr], -1)


def made_up(kind, white, curve, limited=False, subtitle=True, check=True):
    """a recording as the Cube writes it; limited: with black at 16 and white at 235 of 255"""
    p = np.zeros((R.LINES, R.COLUMNS, 3))
    p[:] = (64, 512, 512)
    for i, value in enumerate(CHECK if check else []):
        p[6:66, 240 + i * 224 : 464 + i * 224] = value
    for i, (_, rgb, alpha) in enumerate(PATCHES if subtitle else []):
        share = np.array(rgb, float)
        share = (16 + 219 * share) / 255 if limited else share
        value = samples(white * share**curve @ (np.eye(3) if kind == "sdr" else TO_BT2020.T), kind)
        left = 2 * (X + i * WIDTH)
        p[2 * Y : 2 * (Y + HEIGHT), left : left + 2 * WIDTH] = alpha * value + (1 - alpha) * p[200, 0]
    if kind != "dv":
        p = p.round().astype("<u4")
        words = (p[..., 0] << 20 | p[..., 1] << 10 | p[..., 2]).astype("<u4")
        return words.reshape(-1, 2)[:, ::-1].tobytes()
    p = R.dolby_vision(p.reshape(-1, 3)).reshape(p.shape).round().clip(0, 4095).astype(int)
    i, pt = p[..., 0], np.where(np.arange(R.COLUMNS) % 2 == 0, p[..., 1], p[..., 2])
    pixels = np.stack([i >> 4, (pt & 15) << 4 | i & 15, pt >> 4], -1).astype(np.uint8)
    return pixels.reshape(-1, 8)[:, ::-1].tobytes()


def main():
    count = 0
    for name, (white, black, colors) in RECORDINGS.items():
        kind = name.split("-")[0]
        with gzip.open(os.path.join(HERE, "recordings", name + ".bin.gz")) as f:
            r = R.read(f.read(), kind)
        text = R.report(name, kind, r)
        assert abs(r["nits"][0] / white - 1) < 0.01, text
        assert ("black is black" in text) == black and ("colours right" in text) == colors, text
        count += 1
    for kind, whites in (("sdr", (1.0, 0.6)), ("hdr10", (300, 203)), ("dv", (300, 203))):
        for white in whites:
            for curve in (2.0, 2.4):
                r = R.read(made_up(kind, white, curve), kind)
                text = R.report(kind, kind, r)
                assert abs(r["nits"][0] / white - 1) < 0.02 and abs(r["curve"] - curve) < 0.03, text
                assert "black is black" in text and "colours right" in text, text
                count += 1
        text = R.report(kind, kind, R.read(made_up(kind, whites[0], 2.2, limited=True), kind))
        assert "BLACK IS NOT BLACK" in text, text
        assert R.read(made_up(kind, whites[0], 2.2, subtitle=False), kind) is None
        try:
            R.read(made_up(kind, whites[0], 2.2, check=False), kind)
            raise AssertionError("took another picture for the test video")
        except SystemExit:
            pass
        count += 3
    print(f"{count} recordings read correctly")


if __name__ == "__main__":
    main()
