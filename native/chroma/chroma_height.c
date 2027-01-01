// SPDX-License-Identifier: GPL-2.0-or-later
#include "chroma_height.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

enum { BLOCK = 8, CELLS = BLOCK * BLOCK, ROWS = 10, FIRST = -4, HALF_WIDTH = 960, HALF_HEIGHT = 540 };

static int clamp(int v, int low, int high) {
    return v < low ? low : v > high ? high : v;
}

// Bell curves, one line wide, around each candidate height (or around the colour's place between two columns).
static void bell(float *out, double centre) {
    double sum = 0, w[ROWS];
    for (int k = 0; k < ROWS; k++) sum += w[k] = exp(-(k + FIRST - centre) * (k + FIRST - centre) / 2);
    for (int k = 0; k < ROWS; k++) out[k] = (float) (w[k] / sum);
}

static void centred(float *a) {
    float mean = 0;
    for (int i = 0; i < CELLS; i++) mean += a[i];
    mean /= CELLS;
    for (int i = 0; i < CELLS; i++) a[i] -= mean;
}

static float dot(const float *a, const float *b) {
    float s = 0;
    for (int i = 0; i < CELLS; i++) s += a[i] * b[i];
    return s;
}

int chroma_height_curve(const struct chroma_picture *p, float curve[CHROMA_HEIGHTS]) {
    memset(curve, 0, CHROMA_HEIGHTS * sizeof(*curve));
    if (p->width < 256 || p->height < 256 || p->width > 8192 || p->height > 8192) return -1;

    // The picture without its black bars, at most the middle 1920 x 1080 of it.
    int top = -1, bottom = -1, lit = 0;
    for (int y = 0; y < p->height; y++) {
        const uint16_t *line = p->luma + y * p->luma_stride;
        uint64_t sum = 0;
        int n = 0;
        for (int x = 0; x < p->width; x += 8, n++) sum += line[x];
        if (sum <= (uint64_t) 80 * n) continue;
        if (top < 0) top = y;
        bottom = y;
        lit++;
    }
    if (lit < p->height / 3) return 0;
    int from = (top + 9) / 2 * 2, to = (bottom - 7) / 2 * 2, middle = (from + to) / 4 * 2;
    if (from < middle - HALF_HEIGHT) from = middle - HALF_HEIGHT;
    if (to > middle + HALF_HEIGHT) to = middle + HALF_HEIGHT;
    int left = p->width / 4 * 2 - HALF_WIDTH;
    if (left < 0) left = 0;
    int width = p->width - left < 2 * HALF_WIDTH ? p->width - left : 2 * HALF_WIDTH, height = to - from;
    int columns = width / 2 / BLOCK * BLOCK, blocks_down = height / 2 / BLOCK;
    if (columns <= 0 || blocks_down <= 0) return 0;

    // Brightness at the colour's columns.
    float *side = malloc((size_t) height * columns * sizeof(*side));
    if (!side) return -1;
    float across[ROWS], down[CHROMA_HEIGHTS][ROWS];
    bell(across, 0.25);
    for (int d = 0; d < CHROMA_HEIGHTS; d++) bell(down[d], -1.5 + 0.25 * d);
    for (int y = 0; y < height; y++) {
        const uint16_t *line = p->luma + (from + y) * p->luma_stride + left;
        for (int x = 0; x < columns; x++) {
            float s = 0;
            for (int k = 0; k < ROWS; k++) s += across[k] * line[clamp(2 * x + k + FIRST, 0, width - 1)];
            side[(size_t) y * columns + x] = s;
        }
    }

    int used[2] = {0, 0}, candidates[2] = {0, 0};
    double total[2][CHROMA_HEIGHTS] = {{0}}, squares[2] = {0, 0};
    for (int by = 0; by < blocks_down; by++) {
        for (int bx = 0; bx < columns; bx += BLOCK) {
            float light[ROWS][CELLS], gram[ROWS][ROWS];
            int ready = 0;
            for (int c = 0; c < 2; c++) {
                float colour[CELLS];
                const uint16_t *plane = c ? p->cr : p->cb;
                for (int r = 0; r < BLOCK; r++) {
                    const uint16_t *line = plane + (from / 2 + by * BLOCK + r) * p->chroma_stride + left / 2 + bx;
                    for (int x = 0; x < BLOCK; x++) colour[r * BLOCK + x] = line[x];
                }
                centred(colour);
                float strength = dot(colour, colour);
                if (strength <= CELLS * 16) continue;
                candidates[c]++;
                if (!ready) {
                    for (int k = 0; k < ROWS; k++) {
                        for (int r = 0; r < BLOCK; r++) {
                            int y = clamp(2 * (by * BLOCK + r) + k + FIRST, 0, height - 1);
                            memcpy(light[k] + r * BLOCK, side + (size_t) y * columns + bx, BLOCK * sizeof(float));
                        }
                        centred(light[k]);
                    }
                    for (int a = 0; a < ROWS; a++)
                        for (int b = a; b < ROWS; b++) gram[a][b] = gram[b][a] = dot(light[a], light[b]);
                    ready = 1;
                }
                float match[ROWS], rest[CHROMA_HEIGHTS], low = 2, high = -1;
                for (int k = 0; k < ROWS; k++) match[k] = dot(light[k], colour);
                for (int d = 0; d < CHROMA_HEIGHTS; d++) {
                    float hit = 0, own = 0;
                    for (int a = 0; a < ROWS; a++) {
                        float s = 0;
                        for (int b = 0; b < ROWS; b++) s += gram[a][b] * down[d][b];
                        own += s * down[d][a];
                        hit += match[a] * down[d][a];
                    }
                    rest[d] = 1 - hit * hit / (own > 1e-3f ? own : 1e-3f) / strength;
                    if (rest[d] < low) low = rest[d];
                    if (rest[d] > high) high = rest[d];
                }
                // Only where the colour follows the brightness, and where the height makes a difference.
                if (low >= 0.25f || high - low <= 0.02f) continue;
                double weight = 1 / (low + 0.03);
                for (int d = 0; d < CHROMA_HEIGHTS; d++) total[c][d] += weight * rest[d];
                squares[c] += weight * weight;
                used[c]++;
            }
        }
    }
    free(side);
    double sum = 0;
    int blocks = 0;
    for (int c = 0; c < 2; c++) {
        if (candidates[c] < 20) continue;
        for (int d = 0; d < CHROMA_HEIGHTS; d++) curve[d] += (float) total[c][d];
        sum += squares[c];
        blocks += used[c];
    }
    for (int d = 0; d < CHROMA_HEIGHTS && sum > 0; d++) curve[d] = (float) (curve[d] / sqrt(sum));
    return blocks;
}
