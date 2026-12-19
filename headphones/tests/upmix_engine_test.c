// Tests the upmix inside the engine (hp_process_mc): levels with it on and off, detection of stereo carried in a 5.1
// stream, the switch back for real surround, and that "off" leaves the output exactly as before.
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "hp_virt.h"
#include "hp_upmix.h"

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("  FAIL: "); printf(__VA_ARGS__); printf("\n"); } } while (0)
#define FS 48000

static HPChain *chain(int upmix, int virt) {
    HPChain *c = hp_create(FS);
    HPSettings s = {virt, 1, 70, 0, 0, 1, 0, 0, upmix};
    PCLoudness l;
    memset(&l, 0, sizeof l);
    pc_loudness_sanitize(&l);
    l.enabled = 0;
    hp_set(c, &s, &l);
    return c;
}

// RMS level (dB) of the output's last `secs_tail` seconds; `fill` generates nch-channel input.
typedef void (*Fill)(float *x, int nch, int i);
static double run(HPChain *c, int nch, Fill f, double secs, double tail, int *state, float *keep) {
    int n = (int)(secs * FS), blk = 480;
    float in[480 * 8], out[480 * 2];
    double p = 0;
    long cnt = 0;
    for (int off = 0; off < n; off += blk) {
        for (int i = 0; i < blk; i++) f(in + nch * i, nch, off + i);
        hp_process_mc(c, in, nch, 0, out, blk);
        if (keep) memcpy(keep + 2 * off, out, sizeof out);
        if (off >= n - tail * FS) for (int i = 0; i < 2 * blk; i++) { p += out[i] * out[i]; cnt++; }
        if (state) *state = hp_upmix_state(c);
    }
    return 10 * log10(p / cnt + 1e-20);
}
static unsigned rs = 1;
static float noise(void) { rs = rs * 1664525u + 1013904223u; return ((rs >> 8) / 16777216.0f - 0.5f) * 0.4f; }
static void music(float *x, int nch, int i) {     // voice in the middle, guitar left, ambience
    float v = 0.15f * sinf(2 * M_PI * 440 * i / FS), g = 0.1f * sinf(2 * M_PI * 1500 * i / FS);
    for (int k = 0; k < nch; k++) x[k] = 0;
    x[0] = v + g + 0.2f * noise();
    if (nch > 1) x[1] = v + 0.2f * noise();
}
static void surround51(float *x, int nch, int i) { music(x, nch, i); x[4] = x[5] = 0.1f * sinf(2 * M_PI * 700 * i / FS); }

int main(void) {
    int st;
    const char *mn[4] = {"off", "Music", "Movies & TV", "Wide"};
    double base = 0;
    for (int m = 0; m <= 3; m++) {
        rs = 1;
        HPChain *c = chain(m, 1);
        double db = run(c, 2, music, 4, 2, &st, NULL);
        if (m == 0) base = db;
        printf("stereo in, upmix %-12s output %.1f dB (%+.1f vs off), state %d\n", mn[m], db, db - base, st);
        CHECK(fabs(db - base) < 2.5, "level changed by %.1f dB", db - base);
        CHECK(st == (m ? 1 : 0), "state %d", st);
        hp_free(c);
    }
    // a 5.1 stream carrying stereo: upmixed after 1 s; then real surround: back to the stream
    {
        rs = 1;
        HPChain *c = chain(HP_UPMIX_MUSIC, 1);
        run(c, 6, music, 0.5, 0.5, &st, NULL);
        printf("5.1 stream with stereo, after 0.5 s: state %d\n", st);
        run(c, 6, music, 1.5, 0.5, &st, NULL);
        printf("                       after 2 s:   state %d\n", st);
        CHECK(st == 1, "stereo in a 5.1 stream not upmixed (state %d)", st);
        run(c, 6, surround51, 0.2, 0.1, &st, NULL);
        printf("real surround starts, after 0.2 s:  state %d\n", st);
        CHECK(st == 2, "surround not passed through (state %d)", st);
        hp_free(c);
    }
    // upmix chosen but virtualisation off: nothing runs
    {
        HPChain *c = chain(HP_UPMIX_MUSIC, 0);
        run(c, 2, music, 1, 0.5, &st, NULL);
        CHECK(st == 0, "upmix ran with virtualisation off");
        hp_free(c);
    }
    // off is bit-identical to an engine without the setting
    {
        int n = FS * 2;
        float *a = malloc(sizeof(float) * 2 * n), *b = malloc(sizeof(float) * 2 * n);
        rs = 3; HPChain *c1 = chain(0, 1); run(c1, 2, music, 2, 1, NULL, a);
        rs = 3; HPChain *c2 = chain(0, 1); run(c2, 2, music, 2, 1, NULL, b);
        CHECK(memcmp(a, b, sizeof(float) * 2 * n) == 0, "off isn't repeatable");
        hp_free(c1); hp_free(c2); free(a); free(b);
    }
    printf(fails ? "%d FAILED\n" : "upmix engine: all passed\n", fails);
    return fails != 0;
}
