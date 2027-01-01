// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <stddef.h>
#include <stdint.h>

// From 1.5 lines above to 2.5 lines below the first of a colour sample's two lines, in quarter lines.
enum { CHROMA_HEIGHTS = 17 };

// A decoded 4:2:0 picture with 10 bits per sample. Strides count samples.
struct chroma_picture {
    const uint16_t *luma, *cb, *cr;
    ptrdiff_t luma_stride, chroma_stride;
    int width, height;
};

// How much colour the brightness leaves unexplained for each height; the lowest point is where the colour sits.
// Returns the number of blocks that could tell, or -1 for a picture it cannot read.
int chroma_height_curve(const struct chroma_picture *picture, float curve[CHROMA_HEIGHTS]);
