// Tests hp_upmix: where each kind of stereo sound ends up, the latency, and that nothing is lost or added.
// gcc -O2 -Wall -I<cpp> upmix_test.c <cpp>/hp_upmix.c -lm -o upmix_test && ./upmix_test
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

#include "hp_upmix.h"

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("  FAIL: "); printf(__VA_ARGS__); printf("\n"); } } while (0)
#define FS 48000
#define SECS 3
static const char *NAMES[6] = {"FL", "FR", "FC", "LFE", "BL", "BR"};

static unsigned rs = 1;
static float noise(void) { rs = rs * 1664525u + 1013904223u; return ((rs >> 8) / 16777216.0f - 0.5f) * 0.6f; }

// Runs `mode` on a generated signal; returns the level (dB re input power) of each output channel over the last 2 s.
typedef void (*Gen)(int i, float *l, float *r);
static void run(int mode, Gen g, double db[6]) {
    HPUpmix *u = hp_upmix_create(FS);
    hp_upmix_mode(u, mode);
    int n = FS * SECS;
    float *in = malloc(sizeof(float) * 2 * n), *out = malloc(sizeof(float) * 6 * n);
    rs = 1;
    for (int i = 0; i < n; i++) g(i, &in[2 * i], &in[2 * i + 1]);
    for (int i = 0; i < n; i += 480) hp_upmix_run(u, in + 2 * i, n - i < 480 ? n - i : 480, out + 6 * i);
    double pin = 0, p[6] = {0};
    for (int i = FS; i < n; i++) {
        pin += in[2 * i] * in[2 * i] + in[2 * i + 1] * in[2 * i + 1];
        for (int c = 0; c < 6; c++) p[c] += out[6 * i + c] * out[6 * i + c];
    }
    for (int c = 0; c < 6; c++) db[c] = 10 * log10(p[c] / pin + 1e-12);
    free(in); free(out); hp_upmix_free(u);
}
static void show(const char *what, double db[6]) {
    printf("%-34s", what);
    for (int c = 0; c < 6; c++) printf(" %s %6.1f", NAMES[c], db[c] < -99 ? -99 : db[c]);
    double tot = 0;
    for (int c = 0; c < 6; c++) tot += pow(10, db[c] / 10);
    printf("   total %+.1f dB\n", 10 * log10(tot));
}
static void centred(int i, float *l, float *r) { *l = *r = 0.3f * sinf(2 * M_PI * 1000 * i / FS); }
static void antiphase(int i, float *l, float *r) { *l = 0.3f * sinf(2 * M_PI * 1000 * i / FS); *r = -*l; }
static void hardleft(int i, float *l, float *r) { *l = 0.3f * sinf(2 * M_PI * 1000 * i / FS); *r = 0; }
static void uncorr(int i, float *l, float *r) { (void)i; *l = noise(); *r = noise(); }
static void bass(int i, float *l, float *r) { *l = 0.3f * sinf(2 * M_PI * 50 * i / FS); *r = -*l; }
static void mix(int i, float *l, float *r) {   // a centred voice, a guitar panned left, and room ambience
    float v = 0.2f * sinf(2 * M_PI * 440 * i / FS), g = 0.15f * sinf(2 * M_PI * 1500 * i / FS);
    *l = v + g + 0.3f * noise(); *r = v + 0.3f * noise();
}

int main(void) {
    double d[6];
    const char *mn[4] = {"", "Music", "Movies & TV", "Wide"};
    for (int m = 1; m <= 3; m++) {
        printf("== %s\n", mn[m]);
        run(m, centred, d); show("centred 1 kHz (L = R)", d);
        CHECK(d[4] < -40 && d[5] < -40, "centred sound reached the rears");
        CHECK(d[2] > (m == 2 ? -0.5 : -6), "centre channel too quiet (%.1f dB)", d[2]);
        run(m, antiphase, d); show("out of phase 1 kHz (L = -R)", d);
        CHECK(d[0] < -20 && d[2] < -40, "out-of-phase sound stayed in front");
        run(m, hardleft, d); show("hard left 1 kHz", d);
        CHECK(fabs(d[0]) < 0.3 && d[1] < -40 && d[2] < -40 && d[4] < -40, "a hard-left source moved");
        run(m, uncorr, d); show("uncorrelated noise (ambience)", d);
        // white noise: the rear high-cut (7 or 12 kHz) takes much of its energy, so the rears read low
        CHECK(d[4] > -16 && d[5] > -16 && d[4] > d[2] + 2, "ambience didn't reach the rears");
        run(m, bass, d); show("50 Hz out of phase (bass)", d);
        CHECK(d[4] < -30 && d[2] < -30 && fabs(d[0] + 3) < 0.5, "bass left the front pair, or changed level");
        run(m, mix, d); show("voice + left guitar + ambience", d);
    }
    // latency and exact reconstruction: a hard-left signal comes out in FL, sample for sample, N later
    HPUpmix *u = hp_upmix_create(FS);
    hp_upmix_mode(u, HP_UPMIX_MOVIES);   // width as recorded
    int L = hp_upmix_latency(u), n = FS;
    float *in = calloc(2 * n, sizeof(float)), *out = calloc(6 * n, sizeof(float));
    rs = 7;
    for (int i = 0; i < n; i++) in[2 * i] = noise();
    hp_upmix_run(u, in, n, out);
    double err = 0, ref = 0;
    for (int i = L + 4800; i < n; i++) { double e = out[6 * i] - in[2 * (i - L)]; err += e * e; ref += in[2 * (i - L)] * in[2 * (i - L)]; }
    printf("latency %d samples; hard-left noise through FL: error %.1f dB\n", L, 10 * log10(err / ref));
    CHECK(10 * log10(err / ref) < -60, "FL doesn't reproduce a hard-left input exactly");
    printf(fails ? "%d FAILED\n" : "upmix: all passed\n", fails);
    return fails != 0;
}
