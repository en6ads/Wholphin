// SPDX-License-Identifier: GPL-2.0-or-later
// Pictures made here, with their colour placed at a known height: is that height found?
// cc -O2 -I.. chroma_height_test.c ../chroma_height.c -lm -o chroma_height_test && ./chroma_height_test
#include "chroma_height.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>

enum { W = 1024, H = 640, BAR = 64 };

static uint32_t state = 1;

static float noise(void) {
    state = state * 1664525u + 1013904223u;
    return (float) (state >> 8) / (1 << 24) - 0.5f;
}

// Random shapes, soft enough to exist in 4:2:0. Colour is 0.5 of the brightness, taken around the wanted height.
static void make(uint16_t *luma, uint16_t *cb, uint16_t *cr, double height, int bars) {
    static float a[H + 16][W + 16], b[H + 16][W + 16];
    for (int y = 0; y < H + 16; y++)
        for (int x = 0; x < W + 16; x++) a[y][x] = noise() * 6000;
    for (int y = 0; y < H + 16; y++)
        for (int x = 4; x < W + 12; x++) {
            b[y][x] = 0;
            for (int k = -4; k < 4; k++) b[y][x] += a[y][x + k] / 8;
        }
    for (int y = 4; y < H + 12; y++)
        for (int x = 0; x < W + 16; x++) {
            a[y][x] = 0;
            for (int k = -4; k < 4; k++) a[y][x] += b[y + k][x] / 8;
        }
    for (int y = 0; y < H; y++)
        for (int x = 0; x < W; x++) {
            int bar = bars && (y < BAR || y >= H - BAR);
            float v = 500 + a[y + 8][x + 8];
            luma[y * W + x] = bar ? 64 : (uint16_t) lrintf(v < 100 ? 100 : v > 900 ? 900 : v);
        }
    for (int y = 0; y < H / 2; y++)
        for (int x = 0; x < W / 2; x++) {
            double sum = 0, all = 0;
            for (int k = -4; k <= 5; k++)
                for (int l = -3; l <= 3; l++) {
                    double w = exp(-((k - height) * (k - height) + l * l) / 2);
                    sum += w * a[2 * y + k + 8 < 4 ? 4 : 2 * y + k + 8 > H + 11 ? H + 11 : 2 * y + k + 8][2 * x + l + 8];
                    all += w;
                }
            int bar = bars && (y < BAR / 2 || y >= (H - BAR) / 2);
            cb[y * W / 2 + x] = bar ? 512 : (uint16_t) lrint(512 + sum / all / 2);
            cr[y * W / 2 + x] = bar ? 512 : (uint16_t) lrint(512 - sum / all / 3);
        }
}

static double lowest(const float *c) {
    int i = 1;
    for (int d = 1; d < CHROMA_HEIGHTS - 1; d++) if (c[d] < c[i]) i = d;
    double bend = c[i - 1] - 2 * c[i] + c[i + 1];
    return -1.5 + 0.25 * (i + (c[i - 1] - c[i + 1]) / (2 * bend));
}

int main(void) {
    uint16_t *luma = malloc(W * H * 2), *cb = malloc(W * H / 2), *cr = malloc(W * H / 2);
    struct chroma_picture p = {luma, cb, cr, W, W / 2, W, H};
    float curve[CHROMA_HEIGHTS];
    int failed = 0;
    // Without bars, with black bars, and with 8 bits per sample.
    for (int kind = 0; kind < 3; kind++)
        for (int i = 0; i <= 4; i++) {
            make(luma, cb, cr, i * 0.25, kind == 1);
            for (int n = 0; n < W * H && kind == 2; n++) luma[n] = (luma[n] + 2) / 4 * 4;
            for (int n = 0; n < W * H / 4 && kind == 2; n++) cb[n] = (cb[n] + 2) / 4 * 4, cr[n] = (cr[n] + 2) / 4 * 4;
            int blocks = chroma_height_curve(&p, curve);
            double found = blocks > 0 ? lowest(curve) : 99;
            int ok = blocks > 500 && fabs(found - i * 0.25) < 0.06;
            printf("%s colour at %.2f, found at %.2f in %d blocks%s\n", ok ? "ok  " : "FAIL", i * 0.25, found, blocks, kind == 1 ? ", black bars" : kind == 2 ? ", 8 bits" : "");
            failed += !ok;
        }
    for (int i = 0; i < W * H / 4; i++) cb[i] = cr[i] = 512;
    int grey = chroma_height_curve(&p, curve);
    for (int i = 0; i < W * H; i++) luma[i] = 64;
    int black = chroma_height_curve(&p, curve);
    p.width = 100;
    int tiny = chroma_height_curve(&p, curve);
    int ok = grey == 0 && black == 0 && tiny == -1;
    printf("%s black and white %d, black %d, too small %d\n", ok ? "ok  " : "FAIL", grey, black, tiny);
    free(luma);
    free(cb);
    free(cr);
    return failed + !ok;
}
