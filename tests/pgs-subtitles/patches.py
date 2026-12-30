"""What the test videos show. Shared by the other scripts here."""

import numpy as np

# The subtitle patches: red, green, blue as shares of the full signal, and how opaque
PATCHES = [
    ("white", (1, 1, 1), 1),
    ("75 % grey", (0.75, 0.75, 0.75), 1),
    ("50 % grey", (0.5, 0.5, 0.5), 1),
    ("25 % grey", (0.25, 0.25, 0.25), 1),
    ("black", (0, 0, 0), 1),
    ("red", (1, 0, 0), 1),
    ("green", (0, 1, 0), 1),
    ("blue", (0, 0, 1), 1),
    ("skin", (0.8, 0.55, 0.4), 1),
    ("half see-through", (1, 1, 1), 0.5),
]
X, Y, WIDTH, HEIGHT = 160, 40, 160, 72  # of the first patch, in a picture of 1920 x 1080

# In the video itself, at the top: 15 small patches, to check that a recording is read the right way. 10-bit Y, Cb, Cr
CHECK = [
    (64, 512, 512), (150, 512, 512), (300, 512, 512), (400, 512, 512), (500, 512, 512),
    (640, 512, 512), (300, 560, 512), (300, 464, 512), (300, 512, 560), (300, 512, 464),
    (450, 548, 548), (450, 476, 476), (200, 530, 490), (560, 490, 530), (700, 512, 512),
]  # fmt: skip
CHECK_BOXES = [(12, 60, 248 + i * 224, 456 + i * 224) for i in range(len(CHECK))]  # top, bottom, left, right in 2160p

TO_BT2020 = np.array([[0.6274, 0.3293, 0.0433], [0.0691, 0.9195, 0.0114], [0.0164, 0.0880, 0.8956]])


def pq(light):
    """light, 1 = 10,000 nits -> HDR10 signal"""
    m = np.maximum(light, 0) ** (2610 / 16384)
    return ((0.8359375 + 18.8515625 * m) / (1 + 18.6875 * m)) ** (2523 / 32)


def pq_inverse(signal):
    m = np.maximum(signal, 0) ** (32 / 2523)
    return (np.maximum(m - 0.8359375, 0) / (18.8515625 - 18.6875 * m)) ** (16384 / 2610)
