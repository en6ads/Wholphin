/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Blu-ray 3D (MVC) player core for the Fire TV Cube 3: the access units the player demuxes go to the hardware
 * MVC decoder through libmvc3dplay's hardware path (direct mode: decoder.h264mvc -> /dev/mvc3dhw -> amvideo),
 * and each decoded picture is shown at the time the player decides for it (its audio clock), as for a
 * MediaCodec decoder. The Fire TV AV module's MVC 3D helper sets up the frame packed display when the
 * session starts (mvc3d_player_open) and puts it back when it ends (mvc3d_player_close, or the process dying).
 *
 * Calls: open; then config / au (input, in decode order) from one thread, render / drop (the player's
 * decision for a picture, by pts) from any thread, flush (seek), close.
 */
#ifndef MVC3D_PLAYER_H
#define MVC3D_PLAYER_H

#include <stddef.h>
#include <stdint.h>

typedef struct mvc3d_player mvc3d_player;

/* 1 if this process may open the MVC 3D helper and the decoder input (no session is started) */
int mvc3d_player_available(void);

/*
 * The session: frame packed display, decoder open (takes 3-6 s: the HDMI mode switch). vs_comp_us: the
 * player's early release shift to undo (ExoPlayer: 0.8 x the vsync Android believes in), < 0: default.
 * log: optional, one line per call (start, first picture, stats). NULL if it cannot start.
 */
mvc3d_player *mvc3d_player_open(int width, int height, int vs_comp_us,
				void (*log)(void *ctx, const char *line), void *ctx);
/*
 * 1 if the helper shows the Android UI over both eyes for this session: the player then draws its menus and
 * subtitles once per eye (rows 0-529 of its 1920x1080 UI: left eye, rows 551-1080: right eye); 0: hidden
 */
int mvc3d_player_ui3d(mvc3d_player *p);
/*
 * which eye the stream's base view is: 1 right (Matroska StereoMode 14, or the viewer flipping the eyes), 0 left
 * (every open); from the next decoded picture on. 0 on success
 */
int mvc3d_player_eyes(mvc3d_player *p, int right_first);
/* codec configuration (Annex-B SPS / PPS / subset SPS) */
void mvc3d_player_config(mvc3d_player *p, const uint8_t *data, size_t size);
/* one access unit (Annex-B, base and dependent view), pts in us; -1: the session is broken */
int mvc3d_player_au(mvc3d_player *p, const uint8_t *data, size_t size, int64_t pts_us);
/* show the picture of pts at CLOCK_MONOTONIC release_ns (0: now) */
void mvc3d_player_render(mvc3d_player *p, int64_t pts_us, int64_t release_ns);
/* the picture of pts is not shown */
void mvc3d_player_drop(mvc3d_player *p, int64_t pts_us);
/* a seek: everything queued and decided goes */
void mvc3d_player_flush(mvc3d_player *p);
/* end of the session (display put back by the helper); stats: optional, one line */
void mvc3d_player_close(mvc3d_player *p, char *stats, size_t stats_size);

#endif
