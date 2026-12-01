// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Blu-ray 3D (MVC) player core, see mvc3d_player.h. It was the root helper mvchwd of the first Wholphin FEL 3D
 * builds (stdin messages from the app); with the Fire TV AV module's MVC 3D helper doing the display, it runs
 * in the player's process.
 *
 * A decode thread feeds the access units to the decoder (mvc3d_hw_decode may block while its input is full),
 * an output thread waits for each decoded picture's decision (render at a time, drop) from the player.
 */
#include "mvc3d_player.h"
#include "mvc3dplay.h"
#include "mvc3d_uapi.h"

#include <math.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define NREL 256 /* the player's decisions not yet matched to a picture */
#define NFED 512 /* the pts of the access units fed since the last flush */
#define QMAX 256 /* a backstop only: the player keeps 30 access units ahead of its decisions */

struct rel {
	int64_t pts, due;
	int drop;
};

struct item {
	struct item *next;
	int config;
	unsigned gen;
	int64_t pts;
	size_t n;
	uint8_t d[];
};

struct mvc3d_player {
	mvc3d_hw *h;
	void (*log)(void *ctx, const char *line);
	void *ctx;
	pthread_t dt, ot;
	/*
	 * hwm: the decoder's input side (config, decode, flush). A flush and the decode thread's generation check
	 * plus its decode are one or the other, never interleaved: an access unit from before a seek never reaches
	 * the decoder after that seek's flush.
	 */
	pthread_mutex_t hwm, m, logm;
	pthread_cond_t c;
	struct item *qh, *qt;
	int qn;
	volatile unsigned gen;
	volatile int quit;
	/* (m) */
	struct rel rels[NREL];
	int nrel;
	int64_t fed[NFED];
	unsigned fed_n;
	int shown_since_flush;
	unsigned long shown, late, dropped, held_discards, stale;
	int64_t late_max_ns;
	/*
	 * Pacing. ExoPlayer's release times are snapped to the vsyncs Android believes in (59.94 Hz: the 24 Hz
	 * frame packed mode is set behind its back) and moved 80% of such a vsync early: 23.976 fps pictures come
	 * 33/50 ms apart, and on the real 41.7 ms vsyncs two of them land in one vsync half of the time (the helper
	 * drops one: judder, depending on the start's phase). Their times are smoothed here: due = ideal pts (the
	 * stream's 1 ms Matroska times fitted to its frame grid) + the player's clock offset (averaged, reset on a
	 * jump: seek, pause) + the snap's early shift back (vs_comp).
	 */
	/* the helper spans the Android UI over both eyes (MVC3D_HW_F_UI3D): the player draws it per eye */
	int ui3d;
	int64_t vs_comp_ns;
	int pace_n;
	int64_t g_base, g_last;
	double g_dur;
	double off_est;
	int off_n, off_far;
	unsigned long pace_resets;
};

static void say(struct mvc3d_player *p, const char *fmt, ...) __attribute__((format(printf, 2, 3)));
static void say(struct mvc3d_player *p, const char *fmt, ...)
{
	char line[200];
	va_list ap;

	if (!p->log)
		return;
	va_start(ap, fmt);
	vsnprintf(line, sizeof(line), fmt, ap);
	va_end(ap);
	pthread_mutex_lock(&p->logm);
	p->log(p->ctx, line);
	pthread_mutex_unlock(&p->logm);
}

static int64_t mono_ns(void)
{
	struct timespec t;

	clock_gettime(CLOCK_MONOTONIC, &t);
	return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

static void pace_reset(struct mvc3d_player *p)
{
	p->pace_n = 0;
	p->off_n = 0;
	p->off_far = 0;
}

/* (m held) the smoothed due time of pts from the player's release time raw (ns) */
static int64_t pace(struct mvc3d_player *p, int64_t pts, int64_t raw)
{
	double ideal, o;

	if (p->pace_n == 0) {
		p->g_base = p->g_last = pts;
		p->g_dur = 0;
		p->pace_n = 1;
		ideal = pts;
	} else {
		int64_t d = pts - p->g_last;

		if (p->g_dur == 0 && d > 5000 && d < 110000) {
			/* first guess (1 ms rounded): the nearest standard frame duration, if near one */
			static const double std_us[] = { 1001000.0 / 24, 1000000.0 / 24, 1000000.0 / 25,
							 1001000.0 / 30, 1000000.0 / 30, 1001000.0 / 48,
							 1000000.0 / 48, 1000000.0 / 50, 1001000.0 / 60,
							 1000000.0 / 60 };
			double best = 1e9;

			p->g_dur = d;
			for (unsigned i = 0; i < sizeof(std_us) / sizeof(std_us[0]); i++)
				if (fabs(d - std_us[i]) < 1100 && fabs(d - std_us[i]) < best) {
					best = fabs(d - std_us[i]);
					p->g_dur = std_us[i];
				}
		}
		if (p->g_dur > 0) {
			double k = (double)(pts - p->g_base) / p->g_dur;
			long n = (long)(k + (k >= 0 ? 0.5 : -0.5));
			double fit = p->g_base + n * p->g_dur;

			if (n > 0 && fabs(pts - fit) < 2500) {
				ideal = fit;
				/* refine the duration with the whole span (for the next ones: this pts is 1 ms rounded) */
				if (n >= 8)
					p->g_dur += ((double)(pts - p->g_base) / n - p->g_dur) / 16;
			} else {
				/* not on the grid (frame rate change, a gap): a new grid */
				p->g_base = pts;
				p->g_dur = 0;
				ideal = pts;
				p->pace_resets++;
			}
		} else {
			ideal = pts;
		}
		p->g_last = pts;
		p->pace_n++;
	}
	o = (double)raw - ideal * 1000.0;
	if (p->off_n == 0) {
		p->off_est = o;
		p->off_n = 1;
	} else {
		double dev = o - p->off_est;

		if (fabs(dev) > 100e6 || (fabs(dev) > 40e6 && ++p->off_far >= 3)) {
			/* the player's clock jumped (pause, seek, an audio resync) */
			p->off_est = o;
			p->off_n = 1;
			p->off_far = 0;
			p->pace_resets++;
		} else {
			if (fabs(dev) <= 40e6)
				p->off_far = 0;
			if (p->off_n < 128)
				p->off_n++;
			p->off_est += dev / p->off_n;
		}
	}
	return (int64_t)(ideal * 1000.0 + p->off_est) + p->vs_comp_ns;
}

/* (m held) */
static void q_clear(struct mvc3d_player *p)
{
	while (p->qh) {
		struct item *i = p->qh;

		p->qh = i->next;
		free(i);
	}
	p->qt = NULL;
	p->qn = 0;
}

/* (m held) */
static void fed_add(struct mvc3d_player *p, int64_t pts)
{
	p->fed[p->fed_n++ % NFED] = pts;
}

/* (m held) whether an access unit with this pts was fed since the last flush */
static int fed_has(struct mvc3d_player *p, int64_t pts)
{
	unsigned n = p->fed_n < NFED ? p->fed_n : NFED;

	for (unsigned i = 0; i < n; i++)
		if (p->fed[i] == pts)
			return 1;
	return 0;
}

/* the player's decision for pts: 1 found (*r), 0 none yet, -1 never (later pictures decided) (m held) */
static int find_rel(struct mvc3d_player *p, int64_t pts, struct rel *r)
{
	int later = 0;

	for (int i = 0; i < p->nrel; i++) {
		if (p->rels[i].pts == pts) {
			int k = 0;

			*r = p->rels[i];
			memmove(p->rels + i, p->rels + i + 1, (p->nrel - i - 1) * sizeof(p->rels[0]));
			p->nrel--;
			/* decisions of pictures that never came (well before this one) */
			for (int j = 0; j < p->nrel; j++)
				if (p->rels[j].pts >= pts - 2000000)
					p->rels[k++] = p->rels[j];
			p->nrel = k;
			return 1;
		}
		if (p->rels[i].pts > pts + 500000)
			later = 1;
	}
	return later ? -1 : 0;
}

/* (m held) */
static void add_rel(struct mvc3d_player *p, int64_t pts, int64_t due, int drop)
{
	if (p->nrel == NREL) {
		memmove(p->rels, p->rels + 1, (NREL - 1) * sizeof(p->rels[0]));
		p->nrel--;
		p->stale++;
	}
	p->rels[p->nrel].pts = pts;
	p->rels[p->nrel].due = due;
	p->rels[p->nrel].drop = drop;
	p->nrel++;
}

static void *decode_thread(void *arg)
{
	struct mvc3d_player *p = arg;

	for (;;) {
		struct item *i;

		pthread_mutex_lock(&p->m);
		while (!p->qh && !p->quit)
			pthread_cond_wait(&p->c, &p->m);
		if (p->quit) {
			pthread_mutex_unlock(&p->m);
			break;
		}
		i = p->qh;
		p->qh = i->next;
		if (!p->qh)
			p->qt = NULL;
		p->qn--;
		pthread_cond_broadcast(&p->c);
		pthread_mutex_unlock(&p->m);
		/* not into a decoder of an earlier seek */
		while (i->gen == p->gen && !p->quit && !mvc3d_hw_wait_input(p->h, 20))
			;
		pthread_mutex_lock(&p->hwm);
		if (i->gen == p->gen && !p->quit) {
			if (i->config)
				mvc3d_hw_config(p->h, i->d, i->n);
			else
				mvc3d_hw_decode(p->h, i->d, i->n, i->pts);
		}
		pthread_mutex_unlock(&p->hwm);
		free(i);
	}
	return NULL;
}

static void *output_thread(void *arg)
{
	struct mvc3d_player *p = arg;

	while (!p->quit) {
		int64_t pts;
		unsigned g = p->gen;
		int idx = mvc3d_hw_get_picture(p->h, 20, &pts);

		if (idx < 0)
			continue;
		for (;;) {
			struct rel r;
			int f, known, first;
			int64_t now, at;

			if (p->quit || g != p->gen) {
				mvc3d_hw_discard(p->h, idx);
				p->held_discards++;
				break;
			}
			pthread_mutex_lock(&p->m);
			f = find_rel(p, pts, &r);
			known = f != 0 || fed_has(p, pts);
			first = !p->shown_since_flush;
			pthread_mutex_unlock(&p->m);
			if (!known) {
				/* from before the last flush: no decision will come (a backward seek would wait for ever) */
				mvc3d_hw_discard(p->h, idx);
				p->stale++;
				break;
			}
			if (f == 0) {
				usleep(2000);
				continue;
			}
			if (f < 0 || r.drop) {
				mvc3d_hw_discard(p->h, idx);
				if (f < 0)
					p->stale++;
				else
					p->dropped++;
				break;
			}
			now = mono_ns();
			at = r.due > 0 ? r.due : now;
			if (at < now) {
				if (now - at > p->late_max_ns)
					p->late_max_ns = now - at;
				/* more than a frame late: the next one is due already */
				if (now - at > 45000000 && !first) {
					mvc3d_hw_discard(p->h, idx);
					p->late++;
					break;
				}
				at = now;
			}
			mvc3d_hw_present(p->h, idx, at);
			p->shown++;
			if (first) {
				pthread_mutex_lock(&p->m);
				p->shown_since_flush = 1;
				pthread_mutex_unlock(&p->m);
				say(p, "first %lld", (long long)pts);
			}
			break;
		}
	}
	return NULL;
}

int mvc3d_player_available(void)
{
	return mvc3d_hw_available();
}

int mvc3d_player_ui3d(mvc3d_player *p)
{
	return p ? p->ui3d : 0;
}

int mvc3d_player_eyes(mvc3d_player *p, int right_first)
{
	int r;

	if (!p)
		return -1;
	r = mvc3d_hw_set_eyes(p->h, right_first);
	say(p, "eyes: %s first%s", right_first ? "right" : "left", r ? " (refused)" : "");
	return r;
}

mvc3d_player *mvc3d_player_open(int width, int height, int vs_comp_us,
				void (*log)(void *ctx, const char *line), void *ctx)
{
	struct mvc3d_player *p = calloc(1, sizeof(*p));

	if (!p)
		return NULL;
	p->log = log;
	p->ctx = ctx;
	p->vs_comp_ns = vs_comp_us >= 0 ? (int64_t)vs_comp_us * 1000 : 13350000;
	pthread_mutex_init(&p->hwm, NULL);
	pthread_mutex_init(&p->m, NULL);
	pthread_mutex_init(&p->logm, NULL);
	pthread_cond_init(&p->c, NULL);
	say(p, "pacing on, snap compensation %lld us", (long long)(p->vs_comp_ns / 1000));
	/* this player draws its UI once per eye: it asks for the UI over both eyes */
	p->h = mvc3d_hw_open_flags(width, height, 1, MVC3D_HW_F_UI3D);
	if (!p->h) {
		say(p, "error: the MVC 3D helper did not start a frame packed session");
		goto fail;
	}
	if (pthread_create(&p->dt, NULL, decode_thread, p)) {
		mvc3d_hw_close(p->h);
		goto fail;
	}
	if (pthread_create(&p->ot, NULL, output_thread, p)) {
		pthread_mutex_lock(&p->m);
		p->quit = 1;
		pthread_cond_broadcast(&p->c);
		pthread_mutex_unlock(&p->m);
		pthread_join(p->dt, NULL);
		mvc3d_hw_close(p->h);
		goto fail;
	}
	p->ui3d = !!(mvc3d_hw_start_flags(p->h) & MVC3D_HW_F_UI3D);
	say(p, "ready %dx%d frame packed, UI %s", width, height, p->ui3d ? "per eye" : "hidden");
	return p;
fail:
	pthread_cond_destroy(&p->c);
	pthread_mutex_destroy(&p->logm);
	pthread_mutex_destroy(&p->m);
	pthread_mutex_destroy(&p->hwm);
	free(p);
	return NULL;
}

static int enqueue(struct mvc3d_player *p, int config, const uint8_t *data, size_t size, int64_t pts)
{
	struct item *i = malloc(sizeof(*i) + size);

	if (!i)
		return -1;
	memcpy(i->d, data, size);
	i->next = NULL;
	i->config = config;
	i->pts = pts;
	i->n = size;
	pthread_mutex_lock(&p->m);
	if (p->qn >= QMAX) {
		pthread_mutex_unlock(&p->m);
		free(i);
		say(p, "error: %d access units waiting for the decoder", QMAX);
		return -1;
	}
	i->gen = p->gen;
	if (!config)
		fed_add(p, pts);
	if (p->qt)
		p->qt->next = i;
	else
		p->qh = i;
	p->qt = i;
	p->qn++;
	pthread_cond_broadcast(&p->c);
	pthread_mutex_unlock(&p->m);
	return 0;
}

void mvc3d_player_config(mvc3d_player *p, const uint8_t *data, size_t size)
{
	enqueue(p, 1, data, size, 0);
}

int mvc3d_player_au(mvc3d_player *p, const uint8_t *data, size_t size, int64_t pts_us)
{
	return enqueue(p, 0, data, size, pts_us);
}

void mvc3d_player_render(mvc3d_player *p, int64_t pts_us, int64_t release_ns)
{
	pthread_mutex_lock(&p->m);
	add_rel(p, pts_us, release_ns > 0 ? pace(p, pts_us, release_ns) : 0, 0);
	pthread_mutex_unlock(&p->m);
}

void mvc3d_player_drop(mvc3d_player *p, int64_t pts_us)
{
	pthread_mutex_lock(&p->m);
	add_rel(p, pts_us, 0, 1);
	pthread_mutex_unlock(&p->m);
}

void mvc3d_player_flush(mvc3d_player *p)
{
	pthread_mutex_lock(&p->m);
	p->gen++;
	q_clear(p);
	p->shown_since_flush = 0;
	p->nrel = 0;
	p->fed_n = 0;
	pace_reset(p);
	pthread_cond_broadcast(&p->c);
	pthread_mutex_unlock(&p->m);
	/* after the decode thread's access unit in progress, if any (see hwm) */
	pthread_mutex_lock(&p->hwm);
	mvc3d_hw_flush(p->h);
	pthread_mutex_unlock(&p->hwm);
}

void mvc3d_player_close(mvc3d_player *p, char *stats, size_t stats_size)
{
	char s[200];

	if (!p)
		return;
	pthread_mutex_lock(&p->m);
	p->quit = 1;
	q_clear(p);
	pthread_cond_broadcast(&p->c);
	pthread_mutex_unlock(&p->m);
	pthread_join(p->ot, NULL);
	pthread_join(p->dt, NULL);
	mvc3d_hw_close(p->h);
	snprintf(s, sizeof(s),
		 "shown %lu late %lu dropped %lu stale %lu discarded %lu late_max_ms %lld pace_resets %lu frame_us %.3f",
		 p->shown, p->late, p->dropped, p->stale, p->held_discards, (long long)(p->late_max_ns / 1000000),
		 p->pace_resets, p->g_dur);
	say(p, "stats %s", s);
	if (stats && stats_size)
		snprintf(stats, stats_size, "%s", s);
	pthread_cond_destroy(&p->c);
	pthread_mutex_destroy(&p->logm);
	pthread_mutex_destroy(&p->m);
	pthread_mutex_destroy(&p->hwm);
	free(p);
}
