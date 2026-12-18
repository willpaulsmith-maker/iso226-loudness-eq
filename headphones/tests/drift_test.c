// Tests hp_drift: the output count follows the ratio, a sine comes through clean, and odd block sizes join up.
// gcc -O2 -Wall -I<cpp> drift_test.c <cpp>/hp_drift.c -lm -o drift_test && ./drift_test
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

#include "hp_drift.h"

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL: "); printf(__VA_ARGS__); printf("\n"); } } while (0)

// Feeds `secs` of a 1 kHz (left) / 15 kHz (right) sine at `ratio` in blocks of varying size; returns frames out and
// the worst error against the ideal resampled sine, for each channel, after the first 0.1 s.
static long run(double ratio, double secs, double *errL, double *errR) {
    const double fs = 48000;
    HPDrift *d = hp_drift_create();
    long nin = (long)(secs * fs), done = 0, nout = 0;
    float in[2 * 1200], out[2 * 1300];
    *errL = *errR = 0;
    srand(1);
    while (done < nin) {
        int n = 100 + rand() % 1100;
        if (n > nin - done) n = (int)(nin - done);
        for (int i = 0; i < n; i++) {
            double t = (done + i) / fs;
            in[2 * i] = (float)(0.5 * sin(2 * M_PI * 1000 * t));
            in[2 * i + 1] = (float)(0.5 * sin(2 * M_PI * 15000 * t));
        }
        int m = hp_drift_run(d, in, n, ratio, out, 1300);
        for (int j = 0; j < m; j++) {
            double t = (nout + j) / ratio / fs;                   // where in the input this output sits
            if (t < 0.1) continue;
            double eL = fabs(out[2 * j] - 0.5 * sin(2 * M_PI * 1000 * t));
            double eR = fabs(out[2 * j + 1] - 0.5 * sin(2 * M_PI * 15000 * t));
            if (eL > *errL) *errL = eL;
            if (eR > *errR) *errR = eR;
        }
        nout += m;
        done += n;
    }
    hp_drift_free(d);
    return nout;
}

int main(void) {
    double ratios[] = {1.0, 1.0001, 0.9999, 1.002, 0.998, 1.005, 0.995};
    for (unsigned k = 0; k < sizeof ratios / sizeof *ratios; k++) {
        double eL, eR, r = ratios[k];
        long n = run(r, 10, &eL, &eR);
        double want = 10 * 48000 * r;
        printf("ratio %.4f: %ld frames out (ideal %.0f), worst error 1 kHz %.1f dB, 15 kHz %.1f dB\n", r, n, want,
               20 * log10(eL / 0.5 + 1e-12), 20 * log10(eR / 0.5 + 1e-12));
        CHECK(fabs(n - want) < 20, "ratio %.4f: %ld frames, want %.0f", r, n, want);
        CHECK(eL < 0.5 * 0.001, "ratio %.4f: 1 kHz error %.2g (want below -60 dB)", r, eL);
        CHECK(eR < 0.5 * 0.01, "ratio %.4f: 15 kHz error %.2g (want below -40 dB)", r, eR);
    }
    printf(fails ? "%d FAILED\n" : "drift: all passed\n", fails);
    return fails != 0;
}
