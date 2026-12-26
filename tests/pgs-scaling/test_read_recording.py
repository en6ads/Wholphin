"""Checks read_recording.py with our recordings and with made-up ones.  usage: python3 test_read_recording.py"""

import gzip
import os

import numpy as np
import read_recording as R
from layout import FINE_X, FINE_Y, HEIGHT, USUAL, X, Y, fine_lines

HERE = os.path.dirname(os.path.abspath(__file__))


def from_recordings():
    for kind, white, left in (("hdr10", 307, 1.0), ("dv", 298, 0.98)):
        for when in ("before", "after"):
            results = {}
            for what in ("lines", "letters"):
                with gzip.open(os.path.join(HERE, "recordings", f"{kind}-{what}-{when}.bin.gz")) as f:
                    found, results[what] = R.read(f.read(), kind)
                assert found == what, (kind, when, what, found)
            want = left if when == "after" else 0
            assert np.allclose(results["lines"], want, atol=0.01), (kind, when, results["lines"])
            nits, _, off = results["letters"]
            assert abs(nits - white) < 2, (kind, when, nits)
            assert min(off["the new way"], off["the old way"]) == off["the new way" if when == "after" else "the old way"], (kind, when, off)
            assert off["drawn in 4K"] < 30 if when == "after" else off["drawn in 4K"] > 60, (kind, when, off)
    print("our recordings: right")


def packed(codes, kind):
    """a picture of codes -> the bytes of a recording"""
    codes = np.round(codes).astype(np.uint32)
    if kind == "hdr10":
        words = codes << 20 | 512 << 10 | 512
        return words.reshape(-1, 2)[:, ::-1].astype("<u4").tobytes()
    pixels = np.stack([codes >> 4, codes & 15, codes & 0], -1).astype(np.uint8)
    return pixels.reshape(-1, 8)[:, ::-1].tobytes()


def made_up():
    for kind, white, grounds in (("hdr10", 611, (64, 200, 672)), ("dv", 2544, (0, 635, 2842))):
        for behind in grounds:
            empty = np.full((R.LINES, R.COLUMNS), float(behind))
            assert R.read(packed(empty, kind), kind)[1] is None
            for way, letters in R.expected(white, kind, behind).items():
                for width in (letters.shape[1], 2 * USUAL):
                    recording = empty.copy()
                    recording[2 * Y : 2 * (Y + HEIGHT), 2 * X : 2 * X + width] = letters[:, :width]
                    what, (_, wide, off) = R.read(packed(recording, kind), kind)
                    assert what == "letters" and wide == (width > 2 * USUAL), (kind, behind, way, what)
                    assert min(off, key=off.get) == way and off[way] < 1.5, (kind, behind, way, off)
            fine = fine_lines()
            low = R.LOW[kind]
            sharp = np.where(fine == 0, behind, np.where(fine == 2, white, low)).astype(float)
            through_1080p = np.repeat(np.repeat(sharp.reshape(fine.shape[0] // 2, 2, -1, 2).mean((1, 3)), 2, 0), 2, 1)
            for lines, want in ((sharp, 1), (through_1080p, 0)):
                recording = empty.copy()
                recording[FINE_Y : FINE_Y + fine.shape[0], FINE_X : FINE_X + fine.shape[1]] = lines
                what, left = R.read(packed(recording, kind), kind)
                assert what == "lines" and np.allclose(left, want, atol=0.02), (kind, behind, want, what, left)
    print("made-up recordings: right")


if __name__ == "__main__":
    from_recordings()
    made_up()
