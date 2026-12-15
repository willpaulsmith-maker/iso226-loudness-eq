// Headphone virtualiser (see hp_virt.h for the chain and the model).
#include "hp_virt.h"

#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

#define NIMG 6            // first-order image sources per speaker
#define NTAP (1 + NIMG)   // direct + images
#define NFDN 8
#define FADE 4096         // crossfade between designs (samples; ~85 ms at 48 kHz)
#define SUB 256           // sub-block for parameter ramps
#define NEQ 17            // centre-flattening bands, half an octave apart from 50 Hz

static const double HEAD_A = 0.0875;   // head radius (m)
static const double SOUND_C = 343.0;   // speed of sound (m/s)
static const double SPK_AZ = 30.0;     // speakers at +-30 degrees

// ------------------------------------------------------------------ rooms
typedef struct {
    double W, L, H;        // width (x, left-right), length (y, front-back), height (m)
    double dist;           // listener to each speaker (m)
    double ypos;           // listener's y as a fraction of L
    double absorb;         // wall energy absorption (0..1), same for every surface
    double rt60;           // late reverb decay time (s)
    double wall_lp;        // reflections lose their top above this (Hz, one-pole)
    double damp;           // reverb loop damping (one-pole coefficient: the top decays faster)
    double drr_db;         // late reverb energy against the direct sound at room_pct 100
} Room;

static const Room ROOMS[3] = {
    {4.0, 3.6, 2.5, 1.4, 0.35, 0.30, 0.30, 7000.0, 0.20, -14.0},   // small: a study
    {6.0, 5.0, 2.7, 2.0, 0.35, 0.25, 0.50, 6000.0, 0.25, -11.0},   // medium: a living room
    {14.0, 10.0, 5.0, 3.0, 0.35, 0.18, 1.00, 5000.0, 0.30, -8.0},  // large: a hall
};

// ------------------------------------------------------------------ head model (Brown & Duda 1998)
// theta = angle between the source and the ear's axis (0 = straight at the ear, pi = the far side).
static double head_alpha(double theta) {
    const double amin = 0.1, tmin = 150.0 * M_PI / 180.0;
    return (1.0 + amin / 2.0) + (1.0 - amin / 2.0) * cos(theta / tmin * M_PI);
}
static double head_delay_s(double theta) {   // >= 0: a/c is added so the nearest ear isn't negative
    double t = theta < M_PI / 2 ? -(HEAD_A / SOUND_C) * cos(theta) : (HEAD_A / SOUND_C) * (theta - M_PI / 2);
    return t + HEAD_A / SOUND_C;
}

typedef struct {
    float delay;            // samples (fractional)
    float gain;
    float b0, b1, a1;       // head shadow, first order
    float x1, y1;           // state
} Tap;

typedef struct { double b0, b1, b2, a1, a2; } BQ;

static BQ peak(double f, double fs, double dB, double Q) {
    double A = pow(10.0, dB / 40.0), w0 = 2.0 * M_PI * f / fs, al = sin(w0) / (2.0 * Q), c = cos(w0);
    double a0 = 1.0 + al / A;
    BQ q = {(1.0 + al * A) / a0, (-2.0 * c) / a0, (1.0 - al * A) / a0, (-2.0 * c) / a0, (1.0 - al / A) / a0};
    return q;
}

static BQ highpass2(double f, double fs) {
    double w = 2.0 * M_PI * f / fs, c = cos(w), al = sin(w) / (2.0 * 0.7071), a0 = 1.0 + al;
    BQ q = {(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2.0 * c / a0, (1 - al) / a0};
    return q;
}

static BQ shelf(int high, double f, double fs, double dB) {   // RBJ shelves, S = 1
    double A = pow(10.0, dB / 40.0), w = 2.0 * M_PI * f / fs, c = cos(w);
    double al = sin(w) / sqrt(2.0), sA = 2.0 * sqrt(A) * al;
    BQ q;
    if (high) {
        double a0 = (A + 1) - (A - 1) * c + sA;
        q.b0 = A * ((A + 1) + (A - 1) * c + sA) / a0;
        q.b1 = -2.0 * A * ((A - 1) + (A + 1) * c) / a0;
        q.b2 = A * ((A + 1) + (A - 1) * c - sA) / a0;
        q.a1 = 2.0 * ((A - 1) - (A + 1) * c) / a0;
        q.a2 = ((A + 1) - (A - 1) * c - sA) / a0;
    } else {
        double a0 = (A + 1) + (A - 1) * c + sA;
        q.b0 = A * ((A + 1) - (A - 1) * c + sA) / a0;
        q.b1 = 2.0 * A * ((A - 1) - (A + 1) * c) / a0;
        q.b2 = A * ((A + 1) - (A - 1) * c - sA) / a0;
        q.a1 = -2.0 * ((A - 1) + (A + 1) * c) / a0;
        q.a2 = ((A + 1) + (A - 1) * c - sA) / a0;
    }
    return q;
}

static inline double bq_run(const BQ *q, double *z, double x) {   // transposed direct form II
    double y = q->b0 * x + z[0];
    z[0] = q->b1 * x - q->a1 * y + z[1];
    z[1] = q->b2 * x - q->a2 * y;
    return y;
}

static double bq_mag_db(const BQ *q, double f, double fs) {
    double w = 2.0 * M_PI * f / fs;
    double c1 = cos(w), s1 = -sin(w), c2 = cos(2 * w), s2 = -sin(2 * w);
    double nr = q->b0 + q->b1 * c1 + q->b2 * c2, ni = q->b1 * s1 + q->b2 * s2;
    double dr = 1 + q->a1 * c1 + q->a2 * c2, di = q->a1 * s1 + q->a2 * s2;
    return 10.0 * log10((nr * nr + ni * ni) / (dr * dr + di * di));
}

// ------------------------------------------------------------------ one design of the virtualiser
typedef struct {
    int on;                 // 0: identity (plain stereo)
    double fs;
    int mask, wp;
    float *raw[2], *lp[2];  // per speaker: the input, and a copy with the walls' top-end loss
    float lpz[2], lpa;
    Tap tap[2][NTAP][2];    // [speaker][direct, images][ear]
    int ntap;               // 1 = direct only (room level 0)
    // late reverb
    int rev;
    float *fd[NFDN];
    int flen[NFDN], fpos[NFDN];
    float fg[NFDN], fdz[NFDN], fdp;
    int predelay;
    float rev_gain;
    // flatten a centred mono signal (direct + early), and level it
    int neq;
    BQ eq[NEQ];
    double ez[2][NEQ][2];
    BQ rev_hp;              // keeps the reverb out of the deep bass
    double rhz[2][2];
    float out_gain;
} Virt;

static void virt_free(Virt *v) {
    if (!v) return;
    for (int s = 0; s < 2; s++) { free(v->raw[s]); free(v->lp[s]); }
    for (int k = 0; k < NFDN; k++) free(v->fd[k]);
    free(v);
}

static void set_tap(Tap *t, double fs, double delay_s, double gain, double theta) {
    double alpha = head_alpha(theta), w0 = SOUND_C / HEAD_A, K = 2.0 * fs;
    // H(s) = (2 w0 + alpha s) / (2 w0 + s), bilinear
    double d = 2 * w0 + K;
    t->b0 = (float)((2 * w0 + alpha * K) / d);
    t->b1 = (float)((2 * w0 - alpha * K) / d);
    t->a1 = (float)((2 * w0 - K) / d);
    t->delay = (float)((delay_s + head_delay_s(theta)) * fs);
    t->gain = (float)gain;
    t->x1 = t->y1 = 0;
}

static double ear_theta(double az, int ear) {   // az: source azimuth (rad, + right); ear 0 left, 1 right
    double e = ear ? M_PI / 2 : -M_PI / 2, d = fabs(az - e);
    while (d > M_PI) d = fabs(d - 2 * M_PI);
    return d;
}

static const signed char HAD8[8][8] = {
    {1, 1, 1, 1, 1, 1, 1, 1},   {1, -1, 1, -1, 1, -1, 1, -1}, {1, 1, -1, -1, 1, 1, -1, -1}, {1, -1, -1, 1, 1, -1, -1, 1},
    {1, 1, 1, 1, -1, -1, -1, -1}, {1, -1, 1, -1, -1, 1, -1, 1}, {1, 1, -1, -1, -1, -1, 1, 1}, {1, -1, -1, 1, -1, 1, 1, -1}};

static inline void fdn_step(Virt *v, float inL, float inR, float *oL, float *oR) {
    float y[NFDN], d[NFDN];
    for (int k = 0; k < NFDN; k++) {
        y[k] = v->fd[k][v->fpos[k]];
        v->fdz[k] = (1.0f - v->fdp) * y[k] + v->fdp * v->fdz[k];
        d[k] = v->fdz[k];
    }
    // fast Hadamard (8): three butterfly stages, then 1/sqrt(8)
    for (int h = 1; h < NFDN; h <<= 1)
        for (int i = 0; i < NFDN; i += h << 1)
            for (int j = i; j < i + h; j++) {
                float a = d[j], b = d[j + h];
                d[j] = a + b;
                d[j + h] = a - b;
            }
    const float nrm = 0.35355339f;
    float l = 0, r = 0;
    for (int k = 0; k < NFDN; k++) {
        v->fd[k][v->fpos[k]] = v->fg[k] * d[k] * nrm + (k < NFDN / 2 ? inL : inR);
        if (++v->fpos[k] >= v->flen[k]) v->fpos[k] = 0;
        l += HAD8[1][k] * y[k];
        r += HAD8[2][k] * y[k];
    }
    *oL = l * nrm;
    *oR = r * nrm;
}

static Virt *virt_design(double fs, const HPSettings *s) {
    Virt *v = calloc(1, sizeof(Virt));
    if (!v) return NULL;
    v->fs = fs;
    v->on = s->virt != 0;
    if (!v->on) return v;
    const Room *R = &ROOMS[s->room < 0 ? 0 : s->room > 2 ? 2 : s->room];
    double lvl = (s->room_pct < 0 ? 0 : s->room_pct > 100 ? 100 : s->room_pct) / 100.0;

    int size = 1;
    while (size < (int)(0.25 * fs)) size <<= 1;
    v->mask = size - 1;
    for (int k = 0; k < 2; k++) {
        v->raw[k] = calloc(size, sizeof(float));
        v->lp[k] = calloc(size, sizeof(float));
        if (!v->raw[k] || !v->lp[k]) { virt_free(v); return NULL; }
    }
    v->lpa = (float)(1.0 - exp(-2.0 * M_PI * R->wall_lp / fs));

    // geometry: listener and the two speakers at ear height (1.2 m)
    double lx = R->W / 2, ly = R->L * R->ypos, lz = 1.2;
    double maxdel = 0;
    v->ntap = lvl > 0 ? NTAP : 1;
    double refl = sqrt(1.0 - R->absorb) * lvl;
    for (int sp = 0; sp < 2; sp++) {
        double az = (sp ? 1 : -1) * SPK_AZ * M_PI / 180.0;
        double sx = lx + R->dist * sin(az), sy = ly + R->dist * cos(az), sz = lz;
        double img[NTAP][3] = {{sx, sy, sz},
                               {-sx, sy, sz}, {2 * R->W - sx, sy, sz},
                               {sx, -sy, sz}, {sx, 2 * R->L - sy, sz},
                               {sx, sy, -sz}, {sx, sy, 2 * R->H - sz}};
        for (int i = 0; i < NTAP; i++) {
            double vx = img[i][0] - lx, vy = img[i][1] - ly, vz = img[i][2] - lz;
            double r = sqrt(vx * vx + vy * vy + vz * vz);
            double iaz = atan2(vx, vy);
            double del = (r - R->dist) / SOUND_C;
            double g = i == 0 ? 1.0 : (R->dist / r) * refl;
            if (i > 0 && del > maxdel) maxdel = del;
            for (int e = 0; e < 2; e++) set_tap(&v->tap[sp][i][e], fs, del, g, ear_theta(iaz, e));
        }
    }

    // a centred mono signal (direct + early) at the left ear: its response, smoothed to 1/3 octave, is
    // flattened by NEQ peaking bands (fitted by a few rounds of correction) and levelled to 0 dB in the mids
    enum { NG = 360 };
    static double gf[NG];
    double raw_db[NG], sm[NG];
    for (int g = 0; g < NG; g++) {
        double f = 40.0 * pow(2.0, g / 36.0);   // 40 Hz .. ~41 kHz in 1/36 octave steps
        gf[g] = f;
        if (f >= 0.45 * fs) { raw_db[g] = raw_db[g > 0 ? g - 1 : 0]; continue; }
        double w = 2 * M_PI * f / fs, re = 0, im = 0;
        double pr = 1 - (1 - v->lpa) * cos(w), pi = (1 - v->lpa) * sin(w);
        double lpr = v->lpa * pr / (pr * pr + pi * pi), lpi = -v->lpa * pi / (pr * pr + pi * pi);
        for (int sp = 0; sp < 2; sp++)
            for (int i = 0; i < v->ntap; i++) {
                const Tap *t = &v->tap[sp][i][0];
                double nr = t->b0 + t->b1 * cos(w), ni = -t->b1 * sin(w);
                double dr = 1 + t->a1 * cos(w), di = -t->a1 * sin(w);
                double hr = (nr * dr + ni * di) / (dr * dr + di * di), hi = (ni * dr - nr * di) / (dr * dr + di * di);
                if (i > 0) { double a = hr * lpr - hi * lpi; hi = hr * lpi + hi * lpr; hr = a; }
                double ph = -w * t->delay;
                re += t->gain * (hr * cos(ph) - hi * sin(ph));
                im += t->gain * (hr * sin(ph) + hi * cos(ph));
            }
        raw_db[g] = 10 * log10(re * re + im * im + 1e-20);
    }
    double mid = 0;
    int nm = 0;
    for (int g = 0; g < NG; g++) {   // 1/3 octave smoothing (+-6 steps), in power
        double e = 0;
        int k = 0;
        for (int h = g - 6; h <= g + 6; h++)
            if (h >= 0 && h < NG) { e += pow(10.0, raw_db[h] / 10.0); k++; }
        sm[g] = 10 * log10(e / k);
        if (gf[g] >= 200 && gf[g] <= 800) { mid += sm[g]; nm++; }
    }
    mid /= nm;
    v->neq = NEQ;
    double eg[NEQ], ef[NEQ];
    int eidx[NEQ];
    for (int k = 0; k < NEQ; k++) {
        ef[k] = 50.0 * pow(2.0, k / 2.0);
        eg[k] = 0;
        eidx[k] = (int)lround(36.0 * log2(ef[k] / 40.0));
        if (ef[k] >= 0.42 * fs) ef[k] = 0;   // above what this rate can carry: unused
    }
    for (int round = 0; round < 8; round++) {
        for (int k = 0; k < NEQ; k++) {
            if (ef[k] == 0) continue;
            double tot = sm[eidx[k]] - mid;
            for (int j = 0; j < NEQ; j++)
                if (ef[j] > 0) { BQ q = peak(ef[j], fs, eg[j], 2.13); tot += bq_mag_db(&q, ef[k], fs); }
            eg[k] -= 0.7 * tot;
            if (eg[k] > 8) eg[k] = 8;
            if (eg[k] < -8) eg[k] = -8;
        }
    }
    for (int k = 0; k < NEQ; k++) v->eq[k] = ef[k] > 0 ? peak(ef[k], fs, eg[k], 2.13) : peak(1000.0, fs, 0.0, 1.0);
    v->out_gain = (float)pow(10.0, -mid / 20.0);
    v->rev_hp = highpass2(160.0, fs);

    // late reverb
    if (lvl > 0) {
        double V = R->W * R->L * R->H, S = 2 * (R->W * R->L + R->W * R->H + R->L * R->H);
        double mfp = 4 * V / S, base = 2.2 * mfp / SOUND_C * fs;
        static const double MULT[NFDN] = {1.00, 1.13, 1.27, 1.41, 1.55, 1.69, 1.83, 1.97};
        static const int ADD[NFDN] = {0, 7, 17, 29, 41, 53, 67, 79};
        for (int k = 0; k < NFDN; k++) {
            v->flen[k] = ((int)(base * MULT[k]) + ADD[k]) | 1;
            v->fd[k] = calloc(v->flen[k], sizeof(float));
            if (!v->fd[k]) { virt_free(v); return NULL; }
            v->fg[k] = (float)pow(10.0, -3.0 * v->flen[k] / (fs * R->rt60));
        }
        v->fdp = (float)R->damp;
        v->predelay = (int)(maxdel * fs);
        if (v->predelay > v->mask - 16) v->predelay = v->mask - 16;
        // calibrate: energy of the left output for a unit impulse into the left inputs
        double e = 0;
        int n = (int)(1.5 * R->rt60 * fs);
        for (int i = 0; i < n; i++) {
            float l, r;
            fdn_step(v, i == 0 ? 1.0f : 0.0f, 0.0f, &l, &r);
            e += (double)l * l + (double)r * r;
        }
        for (int k = 0; k < NFDN; k++) { memset(v->fd[k], 0, v->flen[k] * sizeof(float)); v->fpos[k] = 0; v->fdz[k] = 0; }
        // direct energy of one speaker at the two ears (after levelling): ~2 out_gain^2 in the mids
        double direct = 2.0 * v->out_gain * v->out_gain;
        double want = pow(10.0, R->drr_db / 10.0) * lvl * lvl * direct;
        v->rev_gain = e > 0 ? (float)sqrt(want / e) : 0;
        v->rev = 1;
    }
    return v;
}

static inline float rd(const float *buf, int mask, int wp, float delay) {
    float p = (float)wp - delay;
    int i = (int)floorf(p);
    float f = p - (float)i;
    float a = buf[i & mask], b = buf[(i + 1) & mask];
    return a + f * (b - a);
}

static inline void virt_run(Virt *v, float xl, float xr, float *ol, float *or_) {
    if (!v->on) { *ol = xl; *or_ = xr; return; }
    int wp = v->wp;
    float x[2] = {xl, xr};
    for (int s = 0; s < 2; s++) {
        v->raw[s][wp] = x[s];
        v->lpz[s] += v->lpa * (x[s] - v->lpz[s]);
        v->lp[s][wp] = v->lpz[s];
    }
    float out[2] = {0, 0};
    for (int s = 0; s < 2; s++)
        for (int i = 0; i < v->ntap; i++) {
            const float *buf = i ? v->lp[s] : v->raw[s];
            for (int e = 0; e < 2; e++) {
                Tap *t = &v->tap[s][i][e];
                float in = rd(buf, v->mask, wp, t->delay);
                float y = t->b0 * in + t->b1 * t->x1 - t->a1 * t->y1;
                t->x1 = in;
                t->y1 = y;
                out[e] += t->gain * y;
            }
        }
    if (v->rev) {
        float il = (float)bq_run(&v->rev_hp, v->rhz[0], v->lp[0][(wp - v->predelay) & v->mask]);
        float ir = (float)bq_run(&v->rev_hp, v->rhz[1], v->lp[1][(wp - v->predelay) & v->mask]);
        float rl, rr;
        fdn_step(v, il, ir, &rl, &rr);
        out[0] += v->rev_gain * rl / v->out_gain;   // the reverb is calibrated after levelling
        out[1] += v->rev_gain * rr / v->out_gain;
    }
    v->wp = (wp + 1) & v->mask;
    for (int k = 0; k < v->neq; k++) {
        out[0] = (float)bq_run(&v->eq[k], v->ez[0][k], out[0]);
        out[1] = (float)bq_run(&v->eq[k], v->ez[1][k], out[1]);
    }
    *ol = out[0] * v->out_gain;
    *or_ = out[1] * v->out_gain;
}

// ------------------------------------------------------------------ the chain
struct HPChain {
    double fs;
    pthread_mutex_t lock;
    // pending (from hp_set)
    int have_pending;
    HPSettings pend;
    PCLoudness pend_loud;
    Virt *pend_virt;        // a new design, made by hp_set's thread
    // running
    HPSettings cur;
    int have_cur;
    PCLoud *vinyl, *loud;   // two pc_loudness instances: Vinyl before the room, loudness after
    int vinyl_on, loud_on;
    Virt *v, *vnext;
    int fade;
    float bass_now, bass_want;
    BQ bass;
    double bz[2][2];
    float lim_g;
    int lim_hold;
    float lim_rel;
    float peak;
    int limited;
};

HPChain *hp_create(int rate) {
    HPChain *c = calloc(1, sizeof(HPChain));
    if (!c) return NULL;
    c->fs = rate > 8000 ? rate : 48000;
    pthread_mutex_init(&c->lock, NULL);
    c->vinyl = pc_loud_create((int)c->fs);
    c->loud = pc_loud_create((int)c->fs);
    HPSettings off = {0, 1, 70, 0};
    c->v = virt_design(c->fs, &off);
    c->cur = off;
    c->lim_g = 1.0f;
    c->lim_rel = (float)exp(-1.0 / (0.25 * c->fs));
    c->bass = shelf(0, 100.0, c->fs, 0.0);
    return c;
}

void hp_free(HPChain *c) {
    if (!c) return;
    pc_loud_free(&c->vinyl);
    pc_loud_free(&c->loud);
    virt_free(c->v);
    virt_free(c->vnext);
    virt_free(c->pend_virt);
    pthread_mutex_destroy(&c->lock);
    free(c);
}

void hp_set(HPChain *c, const HPSettings *s, const PCLoudness *l) {
    if (!c) return;
    HPSettings n = *s;
    if (n.room < 0) n.room = 0;
    if (n.room > 2) n.room = 2;
    if (n.room_pct < 0) n.room_pct = 0;
    if (n.room_pct > 100) n.room_pct = 100;
    if (!(n.bass_db >= -12)) n.bass_db = n.bass_db > 12 ? 12 : (n.bass_db == n.bass_db ? -12 : 0);
    if (n.bass_db > 12) n.bass_db = 12;
    pthread_mutex_lock(&c->lock);
    int redesign = !c->have_cur || n.virt != c->cur.virt ||
                   (n.virt && (n.room != c->cur.room || n.room_pct != c->cur.room_pct));
    pthread_mutex_unlock(&c->lock);
    Virt *nv = redesign ? virt_design(c->fs, &n) : NULL;   // outside the lock: it takes a few ms
    pthread_mutex_lock(&c->lock);
    c->pend = n;
    c->pend_loud = *l;
    if (nv) { virt_free(c->pend_virt); c->pend_virt = nv; }
    c->cur = n;              // what hp_set compares against next time
    c->have_cur = 1;
    c->have_pending = 1;
    pthread_mutex_unlock(&c->lock);
}

static void apply_pending(HPChain *c) {
    if (pthread_mutex_trylock(&c->lock) != 0) return;
    if (c->have_pending) {
        c->have_pending = 0;
        PCLoudness a = c->pend_loud, b = c->pend_loud;
        // Vinyl instance: vinyl only; loudness instance: everything but vinyl
        a.enabled = 0;
        b.vinyl = 0;
        pc_loudness_sanitize(&a);
        pc_loudness_sanitize(&b);
        c->vinyl_on = pc_loudness_active(&a);
        c->loud_on = pc_loudness_active(&b);
        pc_loud_set(c->vinyl, &a);
        pc_loud_set(c->loud, &b);
        c->bass_want = c->pend.bass_db;
    }
    if (c->pend_virt && !c->vnext) {   // start a crossfade to the new design
        c->vnext = c->pend_virt;
        c->pend_virt = NULL;
        c->fade = 0;
    }
    pthread_mutex_unlock(&c->lock);
}

void hp_process(HPChain *c, float *buf, int frames) {
    if (!c || frames <= 0) return;
    apply_pending(c);
    for (int off = 0; off < frames; off += SUB) {
        int n = frames - off < SUB ? frames - off : SUB;
        float *p = buf + 2 * off;
        // 1. Vinyl feel (pc_loud ramps it in and out, and is a bit-exact bypass while off)
        {
            void *d[1] = {p};
            pc_loud_process(c->vinyl, d, n, 2, PC_LOUD_FLT, 0x3);
        }
        // 2. bass shelf, ramped 0.1 dB per sub-block
        if (c->bass_now != c->bass_want) {
            float d = c->bass_want - c->bass_now;
            c->bass_now += d > 0.1f ? 0.1f : d < -0.1f ? -0.1f : d;
            c->bass = shelf(0, 100.0, c->fs, c->bass_now);
        }
        if (c->bass_now != 0.0f)
            for (int i = 0; i < n; i++)
                for (int k = 0; k < 2; k++) p[2 * i + k] = (float)bq_run(&c->bass, c->bz[k], p[2 * i + k]);
        // 3. virtualiser, crossfading to a new design
        for (int i = 0; i < n; i++) {
            float l, r;
            virt_run(c->v, p[2 * i], p[2 * i + 1], &l, &r);
            if (c->vnext) {
                float l2, r2, t = (float)c->fade / FADE;
                virt_run(c->vnext, p[2 * i], p[2 * i + 1], &l2, &r2);
                l += t * (l2 - l);
                r += t * (r2 - r);
                if (++c->fade >= FADE) {
                    virt_free(c->v);
                    c->v = c->vnext;
                    c->vnext = NULL;
                }
            }
            p[2 * i] = l;
            p[2 * i + 1] = r;
        }
        // 4. ISO 226 loudness (and its own limiter)
        {
            void *d[1] = {p};
            pc_loud_process(c->loud, d, n, 2, PC_LOUD_FLT, 0x3);
        }
        // 5. limiter: linked, no latency, -1 dBFS, 30 ms hold, 250 ms release
        const float ceil = 0.8912509f;
        const int hold = (int)(0.03 * c->fs);
        for (int i = 0; i < n; i++) {
            float a = fabsf(p[2 * i]), b = fabsf(p[2 * i + 1]), pk = a > b ? a : b;
            if (!(pk == pk)) { p[2 * i] = p[2 * i + 1] = 0; continue; }   // NaN guard
            float need = pk > ceil ? ceil / pk : 1.0f;
            if (need < c->lim_g) {
                c->lim_g = need;
                c->lim_hold = hold;
                c->limited = 1;
            } else if (c->lim_hold > 0) {
                c->lim_hold--;
            } else {
                c->lim_g = 1.0f - (1.0f - c->lim_g) * c->lim_rel;
                if (c->lim_g > need) c->lim_g = need;   // never above what this sample allows
            }
            p[2 * i] *= c->lim_g;
            p[2 * i + 1] *= c->lim_g;
            float o = pk * c->lim_g;
            if (o > c->peak) c->peak = o;
        }
    }
}

float hp_peak(HPChain *c, int *limited) {
    float p = c->peak;
    if (limited) *limited = c->limited;
    c->peak = 0;
    c->limited = 0;
    return p;
}

double hp_bass_db(float bass_db, int rate, double f) {
    if (bass_db == 0.0f) return 0.0;
    BQ q = shelf(0, 100.0, rate, bass_db);
    return bq_mag_db(&q, f, rate);
}
