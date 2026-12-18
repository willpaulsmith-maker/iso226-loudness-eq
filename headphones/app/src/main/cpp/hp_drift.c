// See hp_drift.h.
#include "hp_drift.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define HALF 16                 // taps each side
#define TAPS (2 * HALF)
#define PHASES 256
#define CAP 16384               // frames of history the buffer holds (a call's input is cut into pieces that fit)

struct HPDrift {
    float tab[PHASES + 1][TAPS];   // tab[p][k]: weight of x[i - HALF + 1 + k] for an output at i + p / PHASES
    float buf[2 * CAP];
    int have;                      // frames in buf
    double t;                      // position of the next output, in frames from buf[0]
};

static double bessel_i0(double x) {
    double s = 1, t = 1;
    for (int k = 1; k < 40; k++) { t *= (x / (2 * k)) * (x / (2 * k)); s += t; }
    return s;
}

HPDrift *hp_drift_create(void) {
    HPDrift *d = calloc(1, sizeof(HPDrift));
    if (!d) return NULL;
    const double fc = 0.47, beta = 8.0, i0b = bessel_i0(beta);   // cut-off 0.94 x Nyquist (22.6 kHz at 48 kHz)
    for (int p = 0; p <= PHASES; p++) {
        double frac = (double)p / PHASES, sum = 0, w[TAPS];
        for (int k = 0; k < TAPS; k++) {
            double x = (k - HALF + 1) - frac;                      // distance from the output point
            double s = x == 0 ? 2 * fc : sin(2 * M_PI * fc * x) / (M_PI * x);
            double r = x / HALF;
            double win = fabs(r) >= 1 ? 0 : bessel_i0(beta * sqrt(1 - r * r)) / i0b;
            w[k] = s * win;
            sum += w[k];
        }
        for (int k = 0; k < TAPS; k++) d->tab[p][k] = (float)(w[k] / sum);   // unity gain at DC for every phase
    }
    d->have = HALF - 1;            // silence before the first sample: the first output is at x[0]
    d->t = HALF - 1;
    return d;
}

void hp_drift_free(HPDrift *d) { free(d); }

static int run_piece(HPDrift *d, const float *in, int n, double step, float *out, int maxout) {
    memcpy(d->buf + 2 * d->have, in, sizeof(float) * 2 * n);
    d->have += n;
    int m = 0;
    while (m < maxout) {
        int i = (int)d->t;
        if (i + HALF >= d->have) break;                            // needs x[i - HALF + 1 .. i + HALF]
        double ph = (d->t - i) * PHASES;
        int p = (int)ph;
        float a = (float)(ph - p), l = 0, r = 0;
        const float *t0 = d->tab[p], *t1 = d->tab[p + 1], *x = d->buf + 2 * (i - HALF + 1);
        for (int k = 0; k < TAPS; k++) {
            float w = t0[k] + a * (t1[k] - t0[k]);
            l += w * x[2 * k];
            r += w * x[2 * k + 1];
        }
        out[2 * m] = l;
        out[2 * m + 1] = r;
        m++;
        d->t += step;
    }
    int drop = (int)d->t - HALF + 1;                               // frames no later output needs
    if (drop > 0) {
        if (drop > d->have) drop = d->have;
        memmove(d->buf, d->buf + 2 * drop, sizeof(float) * 2 * (d->have - drop));
        d->have -= drop;
        d->t -= drop;
    }
    return m;
}

int hp_drift_run(HPDrift *d, const float *in, int n, double ratio, float *out, int maxout) {
    if (!d || n < 0 || maxout <= 0) return 0;
    if (!(ratio >= 0.995)) ratio = ratio > 1.005 ? 1.005 : 0.995;  // NaN -> 0.995 is harmless; it can't be NaN anyway
    if (ratio > 1.005) ratio = 1.005;
    double step = 1.0 / ratio;
    int m = 0;
    while (n > 0) {
        int piece = CAP - d->have;
        if (piece > n) piece = n;
        if (piece <= 0) break;
        m += run_piece(d, in, piece, step, out + 2 * m, maxout - m);
        in += 2 * piece;
        n -= piece;
    }
    return m;
}
