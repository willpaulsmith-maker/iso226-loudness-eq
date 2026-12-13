// vinyl_dsp.h - "vinyl feel" stage (v16), run before the ISO 226 filters. No Windows dependencies.
//
// What it imitates, in signal order:
//   1. Warmth: a little 2nd harmonic, y = x + a * v^2 with v = x low-passed (4th order, <= 8 kHz) so
//      the added harmonics stay below Nyquist (no aliasing). Level-dependent like the real thing:
//      at 100 % a full-scale tone gets its 2nd harmonic at about -26 dB, a -20 dBFS tone at -46 dB.
//   2. Rumble filter: 2nd-order Butterworth high-pass at 25 Hz (also removes the DC the square adds).
//   3. Elliptical EQ (front L/R only): the side signal S = (L-R)/2 is high-passed (Linkwitz-Riley,
//      4th order) at the "mono bass" frequency, so the bass below it is mono, as on a cutting lathe.
//      The mid signal is untouched, so mono content keeps its exact phase and level.
//   4. Cartridge crosstalk: S scaled to 0.9 (about -26 dB separation) and a further -2 dB shelf on
//      S above 6 kHz (separation gets worse with frequency). Both scale with Amount.
//   5. Tone (all channels except LFE): +1 dB bell at 200 Hz (Q 0.7), -1 dB bell at 3.2 kHz (Q 1),
//      -2.5 dB high shelf at 10 kHz. Gains scale with Amount.
#pragma once
#include "iso226_dsp.h"

namespace vinyl {

using iso226::Biquad;
using iso226::PI;

struct Params {
    int enabled = 0;   // VinylEnabled
    int amount = 100;  // VinylAmountPct, 0..100: tone, crosstalk
    int monoHz = 150;  // VinylMonoHz, below 40 = off, up to 300
    int warmth = 30;   // VinylWarmthPct, 0..100
};

struct Coeffs {
    int on = 0;
    double wa = 0;          // warmth coefficient a
    Biquad wlp[2];          // warmth band-limit
    Biquad rumble;
    int sideHpOn = 0;
    Biquad sideHp[2];       // LR4 high-pass on S
    Biquad sideShelf;
    double sideGain = 1.0;
    Biquad tone[3];
};

inline Biquad lowpass(double f, double fs, double Q) {
    const double w = 2 * PI * f / fs, c = std::cos(w), al = std::sin(w) / (2 * Q), a0 = 1 + al;
    Biquad q;
    q.b0 = (1 - c) / 2 / a0; q.b1 = (1 - c) / a0; q.b2 = q.b0;
    q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
    return q;
}
inline Biquad highpass(double f, double fs, double Q) {
    const double w = 2 * PI * f / fs, c = std::cos(w), al = std::sin(w) / (2 * Q), a0 = 1 + al;
    Biquad q;
    q.b0 = (1 + c) / 2 / a0; q.b1 = -(1 + c) / a0; q.b2 = q.b0;
    q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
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

inline void clampParams(Params& p) {
    p.amount = std::min(std::max(p.amount, 0), 100);
    p.monoHz = std::min(std::max(p.monoHz, 0), 300);
    p.warmth = std::min(std::max(p.warmth, 0), 100);
}

inline void design(Params p, double fs, Coeffs& c) {
    c = Coeffs();
    if (!p.enabled || fs < 8000) return;
    clampParams(p);
    const double amt = p.amount / 100.0;
    c.on = 1;
    c.wa = 0.1 * p.warmth / 100.0;
    const double fw = std::min(8000.0, 0.18 * fs);
    c.wlp[0] = lowpass(fw, fs, 0.5412);   // 4th-order Butterworth
    c.wlp[1] = lowpass(fw, fs, 1.3066);
    c.rumble = highpass(25.0, fs, 0.7071);
    c.sideHpOn = p.monoHz >= 40;
    if (c.sideHpOn) c.sideHp[0] = c.sideHp[1] = highpass(p.monoHz, fs, 0.7071);
    c.sideShelf = highshelf(6000.0, fs, -2.0 * amt);
    c.sideGain = 1.0 - 0.1 * amt;
    c.tone[0] = iso226::peaking(200.0, fs, 1.0 * amt, 0.7);
    c.tone[1] = iso226::peaking(3200.0, fs, -1.0 * amt, 1.0);
    c.tone[2] = highshelf(10000.0, fs, -2.5 * amt);
}

// Response (dB) of the per-channel path (rumble + tone) at f: what mono content hears.
inline double responseDb(const Coeffs& c, double fs, double f) {
    if (!c.on) return 0.0;
    const double w = 2 * PI * f / fs;
    double r = iso226::magDb(c.rumble, w);
    for (const Biquad& q : c.tone) r += iso226::magDb(q, w);
    return r;
}

inline double run(const Biquad& q, double* z, double x) {   // transposed direct form II
    const double y = q.b0 * x + z[0];
    z[0] = q.b1 * x - q.a1 * y + z[1];
    z[1] = q.b2 * x - q.a2 * y;
    return y;
}

// Real-time state. init() outside the audio thread; frame() never allocates.
struct Processor {
    static constexpr int MAXCH = 16;
    double z[MAXCH][12] = {};   // per channel: wlp 2, rumble 1, tone 3 biquads
    double sz[6] = {};          // side: hp 2, shelf 1
    unsigned ch = 0;
    int lfe = -1;               // index of the LFE channel, if any
    bool stereo = false;        // channels 0/1 are front left/right
    bool wasOn = false;

    void init(unsigned channels, unsigned long mask) {
        ch = std::min(channels, (unsigned)MAXCH);
        lfe = -1;
        if (mask & 0x8) {   // SPEAKER_LOW_FREQUENCY: its index is the number of mask bits below it
            int n = 0;
            for (unsigned long b = 1; b < 0x8; b <<= 1) n += (mask & b) ? 1 : 0;
            lfe = n;
        }
        stereo = ch >= 2 && (mask == 0 || (mask & 0x3) == 0x3);
        reset();
    }
    void reset() {
        for (auto& r : z) for (double& v : r) v = 0;
        for (double& v : sz) v = 0;
    }

    void frame(const Coeffs& c, double* f) {
        if (!c.on) { wasOn = false; return; }
        if (!wasOn) { reset(); wasOn = true; }
        for (unsigned k = 0; k < ch; ++k) {
            if ((int)k == lfe) continue;
            double* s = z[k];
            double x = f[k];
            if (c.wa > 0) {
                const double v = run(c.wlp[1], s + 2, run(c.wlp[0], s, x));
                x += c.wa * v * v;
            }
            f[k] = run(c.rumble, s + 4, x);
        }
        if (stereo) {
            const double m = 0.5 * (f[0] + f[1]);
            double sd = 0.5 * (f[0] - f[1]);
            if (c.sideHpOn) sd = run(c.sideHp[1], sz + 2, run(c.sideHp[0], sz, sd));
            sd = run(c.sideShelf, sz + 4, sd) * c.sideGain;
            f[0] = m + sd;
            f[1] = m - sd;
        }
        for (unsigned k = 0; k < ch; ++k) {
            if ((int)k == lfe) continue;
            double* s = z[k] + 6;
            double x = f[k];
            x = run(c.tone[0], s, x);
            x = run(c.tone[1], s + 2, x);
            f[k] = run(c.tone[2], s + 4, x);
        }
    }
};

}  // namespace vinyl
