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
    int keepLevel = 0;   // 1 = no headroom preamp (overall level unchanged); peaks go through the Limiter
    int holdTreble = 0;  // above 12.5 kHz, where ISO 226 has no data: 0 fade to flat, 1 hold the 12.5 kHz gain
                         // up to 20 kHz (v17), 2 continue the 10 -> 12.5 kHz slope, never past the bass
                         // boost (the 20 Hz gain) at the same level (v21)
};

struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
};

// One band per table frequency, plus (holdTreble) four more above 12.5 kHz, fitted with the others:
// shelves at 13 and 17.5 kHz and peaking bands at 15 and 17 kHz. A single shelf left a dip of up to
// 0.7 dB just above 12.5 kHz when holding, and two shelves couldn't follow a steep continued slope
// (up to 2.9 dB short at 96 kHz, 8 dB off with some settings); this set stays within about 0.5 dB.
#ifndef ISO226_SHELVES
// negative: a peaking band (Q BAND_Q) there. Each is used only well below Nyquist (under 0.4 fs), so the
// last three only at high sample rates (88.2 kHz and up), where the fit runs on to 80 kHz.
#define ISO226_SHELVES 13000.0, -15000.0, -17000.0, 17500.0, -20000.0, -24000.0, 28000.0
#endif
constexpr double SHELF_HZ[] = {ISO226_SHELVES};
constexpr int NSHELF = (int)(sizeof(SHELF_HZ) / sizeof(SHELF_HZ[0]));
constexpr int MAXB = NB + NSHELF;

// The target above 12.5 kHz at f: held, or the slope of the last ISO 226 step (10 -> 12.5 kHz, in dB
// per octave) carried on, capped in size at the larger of the bass boost (t[0], the 20 Hz gain) and
// the 12.5 kHz gain itself, and at the Max boost / cut limit.
inline double trebleAbove(const Params& p, const double* t, double f) {
    const double t12 = t[NB - 1];
    if (p.holdTreble != 2) return t12;
    const double slope = (t12 - t[NB - 2]) / std::log2(FREQ[NB - 1] / FREQ[NB - 2]);
    const double v = t12 + slope * std::log2(f / FREQ[NB - 1]);
    const double cap = std::min(std::max(std::fabs(t[0]), std::fabs(t12)), (double)p.limit);
    return std::min(cap, std::max(-cap, v));
}

struct Coeffs {
    double pre = 1.0;  // linear preamp (headroom for boosts)
    int n = 0;         // number of active biquads
    int softclip = 0;  // keepLevel is on (no preamp); the APO's Limiter catches the peaks
    double limThr = 0.891;  // the Limiter's ceiling: -1 dBFS, raised when Windows turns the volume down after us
    double gain = 1.0;      // pre-gain (v28): the input turned down before everything (vinyl, the filters), for headroom
    double vocal = 0.0;     // vocal enhancement (v30), 0..1: right after the pre-gain (pc_vocal.c)
    Biquad bq[MAXB];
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

inline Biquad highshelf(double f, double fs, double dB) {   // RBJ, slope S = 1
    const double A = std::pow(10.0, dB / 40.0), w = 2 * PI * f / fs, c = std::cos(w);
    const double al = std::sin(w) / std::sqrt(2.0), sA = 2 * std::sqrt(A) * al;
    const double a0 = (A + 1) - (A - 1) * c + sA;
    Biquad q;
    q.b0 = A * ((A + 1) + (A - 1) * c + sA) / a0;
    q.b1 = -2 * A * ((A - 1) + (A + 1) * c) / a0;
    q.b2 = A * ((A + 1) + (A - 1) * c - sA) / a0;
    q.a1 = 2 * ((A - 1) - (A + 1) * c) / a0;
    q.a2 = ((A + 1) - (A - 1) * c - sA) / a0;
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

// Fit a cascade of peaking biquads to the target curve: one band at each of the 29 table
// frequencies, Q 2.15 (about 2/3 octave, so neighbours overlap and the sum is smooth), gains by
// least squares on a grid of 4 points per third octave from 20 Hz to 12.5 kHz, the target between
// table frequencies interpolated in dB over log f. A peaking filter's dB response is close to
// proportional to its gain, so with a fixed unit-gain basis B the gains are g = P t,
// P = (B'B + lambda I)^-1 B', plus a few correction passes g += P (t - R(g)). (Until 2026-11-29 it
// was Q 4.32 fitted at the table frequencies only, which left dips of up to 2.8 dB between them.)
// If fitErrDb is non-null it receives the worst |target - response| on the grid.
// Same maths as pc_loudness.c in Surround Bridge / Surround Player.
constexpr double BAND_Q = 2.15;
constexpr int NG = 4 * (NB - 1) + 1;
constexpr int NGX = NG + 33;   // holdTreble: the grid goes on in 1/12-octave steps from 12.5 to 80 kHz

inline void design(const Params& p, double fs, Coeffs& out, double* fitErrDb = nullptr) {
    out = Coeffs();
    if (fitErrDb) *fitErrDb = 0;
    if (!p.enabled || p.strength <= 0 || fs < 8000) return;

    double t[NB];
    targetGains(p, t);

    int idx[NB], m = 0;
    for (int i = 0; i < NB; ++i)
        if (FREQ[i] < 0.45 * fs) idx[m++] = i;
    // holdTreble: a high shelf as one more band, fitted together with the rest (only if the 12.5 kHz band
    // exists and the shelf is well below Nyquist)
    int ns = 0;   // shelves: those well below Nyquist
    if (p.holdTreble && m == NB)
        while (ns < NSHELF && std::fabs(SHELF_HZ[ns]) < 0.4 * fs) ++ns;
    const bool shelf = ns > 0;
    const int mt = m;   // table bands
    auto band = [&](int j, double dB) {
        if (j < mt) return peaking(FREQ[idx[j]], fs, dB, BAND_Q);
        const double f = SHELF_HZ[j - mt];
        return f < 0 ? peaking(-f, fs, dB, BAND_Q) : highshelf(f, fs, dB);
    };
    const int mb = m + ns;

    // the grid and the target on it
    double wg[NGX], tg[NGX];
    int ng = 0;
    for (int k = 0; k < NG; ++k) {
        const double pos = k / 4.0, f = FREQ[0] * std::pow(FREQ[NB - 1] / FREQ[0], pos / (NB - 1));
        if (f >= 0.45 * fs) break;
        const int i = std::min((int)pos, NB - 2);
        const double x = pos - i;
        wg[ng] = 2.0 * PI * f / fs;
        tg[ng] = t[i] + x * (t[i + 1] - t[i]);
        ++ng;
    }
    if (shelf)
        for (int k = 1; k <= NGX - NG; ++k) {
            const double f = FREQ[NB - 1] * std::pow(2.0, k / 12.0);
            if (f > 80000.0 || f >= 0.45 * fs) break;
            wg[ng] = 2.0 * PI * f / fs;
            // on above 20 kHz too (high sample rates), so the fit holds the treble at its cap there instead of
            // letting it climb on into the ultrasonic
            tg[ng] = trebleAbove(p, t, f);
            ++ng;
        }

    // P = (B'B + lambda I)^-1 B' with B the unit-gain responses
    static thread_local double B[NGX][MAXB], P[MAXB][NGX];
    double M[MAXB][2 * MAXB];
    m = mb;   // from here on m counts the shelf too
    for (int j = 0; j < m; ++j) {
        const Biquad q = band(j, 6.0);
        for (int k = 0; k < ng; ++k) B[k][j] = magDb(q, wg[k]) / 6.0;
    }
    for (int a = 0; a < m; ++a)
        for (int b = 0; b < 2 * m; ++b) {
            double v = 0;
            if (b < m) {
                for (int k = 0; k < ng; ++k) v += B[k][a] * B[k][b];
                if (a == b) v += 0.01;
            } else {
                v = (b - m == a) ? 1.0 : 0.0;
            }
            M[a][b] = v;
        }
    for (int c = 0; c < m; ++c) {   // Gauss-Jordan
        int piv = c;
        for (int a = c + 1; a < m; ++a)
            if (std::fabs(M[a][c]) > std::fabs(M[piv][c])) piv = a;
        if (piv != c)
            for (int b = 0; b < 2 * m; ++b) std::swap(M[c][b], M[piv][b]);
        const double d = M[c][c];
        for (int b = 0; b < 2 * m; ++b) M[c][b] /= d;
        for (int a = 0; a < m; ++a)
            if (a != c && M[a][c] != 0) {
                const double f = M[a][c];
                for (int b = 0; b < 2 * m; ++b) M[a][b] -= f * M[c][b];
            }
    }
    for (int j = 0; j < m; ++j)
        for (int k = 0; k < ng; ++k) {
            double v = 0;
            for (int a = 0; a < m; ++a) v += M[j][m + a] * B[k][a];
            P[j][k] = v;
        }

    const double lim = p.limit * 2.0 + 6.0;
    double g[MAXB] = {0}, res[NGX];
    Biquad tmp[MAXB];
    for (int it = 0; it <= 4; ++it) {
        for (int k = 0; k < m; ++k) tmp[k] = band(k, g[k]);
        double worst = 0;
        for (int k = 0; k < ng; ++k) {
            double R = 0;
            for (int j = 0; j < m; ++j) R += magDb(tmp[j], wg[k]);
            res[k] = tg[k] - R;
            worst = std::max(worst, std::fabs(res[k]));
        }
        if (fitErrDb) *fitErrDb = worst;
        if (it == 4) break;
        for (int j = 0; j < m; ++j) {
            double d = 0;
            for (int k = 0; k < ng; ++k) d += P[j][k] * res[k];
            g[j] = std::min(lim, std::max(-lim, g[j] + d));
        }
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

    // All bands or none: the APO keeps filter state per slot k, so dropping a near-zero band would
    // shift every band above it onto another band's state when the settings change.
    bool any = false;
    for (int k = 0; k < m; ++k) any = any || std::fabs(g[k]) >= 0.02;
    if (any)
        for (int k = 0; k < m; ++k) out.bq[out.n++] = tmp[k];
}

// Response (dB) of the designed cascade at f, without the headroom preamp: what the graph draws.
inline double responseDb(const Coeffs& c, double fs, double f) {
    const double w = 2.0 * PI * f / fs;
    double r = 0;
    for (int k = 0; k < c.n; ++k) r += magDb(c.bq[k], w);
    return r;
}

// The peak limiter after the filters (v14). Until v13 it was a per-sample tanh soft clip above
// 0.95, which is a clipper: with Keep overall level on and a big bass boost on loud music it was
// driven 10 dB and more into saturation and distorted (a 40 Hz tone: 3rd harmonic at -10 dB).
// This is a gain limiter linked across channels with no added latency: the gain is T / envelope,
// the envelope jumps to the largest |sample| of a frame, holds HOLD_S (longer than half a 20 Hz
// cycle, so the gain doesn't ripple with the waveform) and then falls with RELEASE_S. Only the
// first rise of a new peak is shaped; after that it's a smooth level change (3rd harmonic -57 dB).
// Nothing leaves above T. Same as Surround Bridge / Surround Player's pc_loudness.c.
struct Limiter {
    static constexpr double T = 0.891;          // -1 dBFS
    static constexpr double HOLD_S = 0.030;
    static constexpr double RELEASE_S = 0.250;
    double env = 0, rel = 0;
    double thr = T;   // the ceiling; above T when a software volume after us leaves headroom (follow volume)
    int hold = 0, holdN = 0;

    void init(double fs) {
        rel = std::exp(-1.0 / (RELEASE_S * fs));
        holdN = (int)(HOLD_S * fs);
        reset();
    }
    void reset() { env = 0; hold = 0; }
    bool active() const { return env > 0; }   // still reducing gain

    // One frame of ch samples, in place.
    void frame(double* f, unsigned ch) {
        double pk = 0;
        for (unsigned c = 0; c < ch; ++c) pk = std::max(pk, std::fabs(f[c]));
        if (env > 0 && env <= thr) env = 0;   // the ceiling went up past the envelope: unity gain
        if (pk > thr && pk >= env) {
            env = pk;
            hold = holdN;
        } else if (env > 0) {
            if (hold > 0) --hold;
            else {
                env *= rel;
                if (env <= thr) env = 0;   // back to unity gain
            }
            if (pk > thr && pk > env) { env = pk; hold = holdN; }
        }
        if (env > 0) {
            const double g = thr / env;
            for (unsigned c = 0; c < ch; ++c) f[c] *= g;
        }
    }
};

}  // namespace iso226
