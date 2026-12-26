"""What the test videos show, and the letters. Shared by the other scripts here."""

import os

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))

# The letters: place and size in a picture of 1920 x 1080. As a subtitle of usual width, only the left part is there
X, Y, WIDTH, HEIGHT, USUAL = 200, 38, 1520, 84, 748

# The fine lines, in a picture of 3840 x 2160: upright, level, chequerboard, and plain white, side by side
FINE_X, FINE_Y, FINE_WIDTH, FINE_HEIGHT, GAP = 400, 90, 200, 100, 80


def letters(size):
    """-> white share and opacity, 0 to 1. size: "1080p" as in the subtitle, "4k" the same letters drawn at twice the size"""
    picture = np.asarray(Image.open(os.path.join(HERE, f"letters-{size}.png")), float) / 255
    return picture[..., 0], picture[..., 1]


def fine_lines():
    """0 nothing, 1 black, 2 white"""
    y, x = np.mgrid[:FINE_HEIGHT, : 4 * FINE_WIDTH + 3 * GAP]
    field = x // (FINE_WIDTH + GAP)
    white = np.where(field == 0, x % 2, np.where(field == 1, y % 2, np.where(field == 2, (x + y) % 2, 1)))
    return np.where(x % (FINE_WIDTH + GAP) >= FINE_WIDTH, 0, 1 + white)
