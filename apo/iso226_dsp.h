// iso226_dsp.h - ISO 226:2003 loudness compensation DSP (no Windows dependencies)
#pragma once
#include <algorithm>
#include <cmath>
#include <complex>

namespace iso226 {

constexpr int NB = 29;
constexpr double PI = 3.14159265358979323846;

static const double FREQ[NB] = {
    20, 25, 31.5, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500,
    630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000,
    10000, 12500};
static const double AF[NB] = {
    0.532, 0.506, 0.480, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.330,
    0.315, 0.301, 0.288, 0.276, 0.267, 0.259, 0.253, 0.250, 0.246, 0.244,
    0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301};
static const double LU[NB] = {
    -31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5,
    -3.1, -2.0, -1.1, -0.4, 0.0, 0.3, 0.5, 0.0, -2.7, -4.1,
    -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1};
static const double TF[NB] = {
    78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9,
    14.4, 11.4, 8.6, 6.2, 4.4, 3.0, 2.2, 2.4, 3.5, 1.7,
    -1.3, -4.2, -6.0, -5.4, 1.5, 6.0, 12.6, 13.9, 12.3};

struct Params {
    int listen = 60;     // listening level, dB SPL (10..120)
    int ref = 83;        // reference level, dB SPL
    int strength = 100;  // percent
    int limit = 15;      // max boost/cut, dB
    int enabled = 1;
    int extrapolate = 1; // evaluate formula outside 20..90 phon
    int keepLevel = 0;   // 1 = no headroom preamp (overall level unchanged); peaks are soft-limited
};

struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
};

struct Coeffs {
    double pre = 1.0;  // linear preamp (headroom for boosts)
    int n = 0;         // number of active biquads
    int softclip = 0;  // soft-limit peaks near full scale (used with keepLevel)
    Biquad bq[NB];
};

inline double splAtPhon(int i, double phon) {
    double a = 4.47e-3 * (std::pow(10.0, 0.025 * phon) - 1.15) +
               std::pow(0.4 * std::pow(10.0, (TF[i] + LU[i]) / 10.0 - 9.0), AF[i]);
    return (10.0 / AF[i]) * std::log10(std::max(a, 1e-12)) - LU[i] + 94.0;
}
inline double deviation(int i, double phon) { return splAtPhon(i, phon) - phon; }

inline Biquad peaking(double f, double fs, double dB, double Q) {
    const double A = std::pow(10.0, dB / 40.0);
    const double w0 = 2.0 * PI * f / fs;
    const double alpha = std::sin(w0) / (2.0 * Q);
    const double c = std::cos(w0);
    const double a0 = 1.0 + alpha / A;
    Biquad q;
    q.b0 = (1.0 + alpha * A) / a0;
    q.b1 = (-2.0 * c) / a0;
    q.b2 = (1.0 - alpha * A) / a0;
    q.a1 = (-2.0 * c) / a0;
    q.a2 = (1.0 - alpha / A) / a0;
    return q;
}

inline double magDb(const Biquad& q, double w) {
    const std::complex<double> z1 = std::polar(1.0, -w), z2 = std::polar(1.0, -2.0 * w);
    const std::complex<double> num = q.b0 + q.b1 * z1 + q.b2 * z2;
    const std::complex<double> den = 1.0 + q.a1 * z1 + q.a2 * z2;
    return 20.0 * std::log10(std::abs(num) / std::abs(den));
}

// Target gain (dB) at each table frequency.
inline void targetGains(const Params& p, double* t) {
    double listen = p.listen, ref = p.ref;
    if (!p.extrapolate) {
        listen = std::min(std::max(listen, 20.0), 90.0);
        ref = std::min(std::max(ref, 20.0), 90.0);
    }
    const double s = p.strength / 100.0, lim = p.limit;
    for (int i = 0; i < NB; ++i)
        t[i] = std::min(lim, std::max(-lim, s * (deviation(i, listen) - deviation(i, ref))));
}

// Fit a cascade of peaking biquads (1/3-octave, Q=4.32) to the target curve.
// If fitErrDb is non-null it receives the worst |target - response| at the table freqs.
inline void design(const Params& p, double fs, Coeffs& out, double* fitErrDb = nullptr) {
    out = Coeffs();
    if (fitErrDb) *fitErrDb = 0;
    if (!p.enabled || p.strength <= 0 || fs < 8000) return;

    double t[NB];
    targetGains(p, t);

    int idx[NB], m = 0;
    for (int i = 0; i < NB; ++i)
        if (FREQ[i] < 0.45 * fs) idx[m++] = i;

    const double Q = 4.32, lim = p.limit * 2.0 + 6.0;
    double g[NB] = {0};
    Biquad tmp[NB];
    for (int it = 0; it < 80; ++it) {
        for (int k = 0; k < m; ++k) tmp[k] = peaking(FREQ[idx[k]], fs, g[k], Q);
        double step[NB];
        for (int k = 0; k < m; ++k) {
            const double w = 2.0 * PI * FREQ[idx[k]] / fs;
            double R = 0;
            for (int j = 0; j < m; ++j) R += magDb(tmp[j], w);
            step[k] = 0.5 * (t[idx[k]] - R);
        }
        for (int k = 0; k < m; ++k) g[k] = std::min(lim, std::max(-lim, g[k] + step[k]));
    }

    for (int k = 0; k < m; ++k) tmp[k] = peaking(FREQ[idx[k]], fs, g[k], Q);

    if (fitErrDb) {
        double worst = 0;
        for (int k = 0; k < m; ++k) {
            const double w = 2.0 * PI * FREQ[idx[k]] / fs;
            double R = 0;
            for (int j = 0; j < m; ++j) R += magDb(tmp[j], w);
            worst = std::max(worst, std::fabs(t[idx[k]] - R));
        }
        *fitErrDb = worst;
    }

    // Headroom: find the peak of the whole cascade on a log grid.
    double peak = 0;
    const double fHi = std::min(20000.0, 0.45 * fs);
    for (int s = 0; s < 256; ++s) {
        const double f = 20.0 * std::pow(fHi / 20.0, s / 255.0);
        const double w = 2.0 * PI * f / fs;
        double R = 0;
        for (int j = 0; j < m; ++j) R += magDb(tmp[j], w);
        peak = std::max(peak, R);
    }
    if (p.keepLevel) {
        out.pre = 1.0;
        out.softclip = 1;
    } else {
        out.pre = std::pow(10.0, -peak / 20.0);
    }

    for (int k = 0; k < m; ++k)
        if (std::fabs(g[k]) >= 0.02) out.bq[out.n++] = tmp[k];
}

}  // namespace iso226
